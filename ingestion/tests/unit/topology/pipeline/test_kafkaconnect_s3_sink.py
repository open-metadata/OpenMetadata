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
"""Lineage for the Confluent S3 sink, which writes each topic under <topics.dir>/<topic>/."""

import fnmatch
import uuid
from types import SimpleNamespace
from unittest.mock import MagicMock

import pytest

from metadata.generated.schema.entity.data.container import Container
from metadata.generated.schema.entity.data.pipeline import Pipeline
from metadata.generated.schema.entity.data.topic import Topic
from metadata.generated.schema.metadataIngestion.pipelineServiceMetadataPipeline import (
    LineageInformation,
    PipelineServiceMetadataPipeline,
)
from metadata.generated.schema.type.basic import FullyQualifiedEntityName
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.ingestion.ometa.utils import model_str
from metadata.ingestion.source.pipeline.kafkaconnect.metadata import KafkaconnectSource
from metadata.ingestion.source.pipeline.kafkaconnect.models import (
    KafkaConnectPipelineDetails,
    KafkaConnectTopics,
)
from metadata.ingestion.source.pipeline.kafkaconnect.sinks import DefaultResolver, get_resolver
from metadata.ingestion.source.pipeline.kafkaconnect.sinks.s3 import S3SinkResolver
from metadata.utils import fqn

S3_SINK = "io.confluent.connect.s3.S3SinkConnector"
BUCKET = "landing-bucket"
STORAGE_SERVICE = "s3_storage"
MESSAGING_SERVICE = "kafka_prod"
TOPICS = ("orders", "payments")


def _sink_config(topics: tuple[str, ...] = TOPICS, **overrides: str) -> dict:
    return {
        "connector.class": S3_SINK,
        "topics": ",".join(topics),
        "s3.bucket.name": BUCKET,
        **overrides,
    }


def _resolved(config: dict, topics: list[KafkaConnectTopics] | None = None) -> list[tuple]:
    datasets = get_resolver(S3_SINK).resolve_datasets(config, topics)
    return [(d.parent_container, d.container_name, d.source_topic) for d in datasets]


class TestS3SinkResolver:
    @pytest.mark.parametrize("connector_class", [S3_SINK, "S3_SINK"], ids=["self-managed", "confluent-cloud"])
    def test_registered_under_the_connector_class(self, connector_class):
        assert isinstance(get_resolver(connector_class), S3SinkResolver)

    @pytest.mark.parametrize(
        "overrides,paths",
        [
            ({}, ["topics/orders", "topics/payments"]),
            ({"topics.dir": ""}, ["orders", "payments"]),
            ({"topics.dir": "raw"}, ["raw/orders", "raw/payments"]),
            ({"topics.dir": "/raw/kafka/"}, ["raw/kafka/orders", "raw/kafka/payments"]),
        ],
        ids=["default-topics-dir", "empty-topics-dir", "topics-dir", "nested-topics-dir-with-slashes"],
    )
    def test_each_topic_resolves_to_its_own_prefix(self, overrides, paths):
        assert _resolved(_sink_config(**overrides)) == [
            (BUCKET, path, topic) for path, topic in zip(paths, TOPICS, strict=True)
        ]

    def test_discovered_topics_are_used_over_the_config_list(self):
        """A topics.regex subscription names no topic in its config; discovery supplies them."""
        config = _sink_config(**{"topics.regex": "orders_.*"})
        config.pop("topics")

        assert _resolved(config, [KafkaConnectTopics(name="orders_eu")]) == [(BUCKET, "topics/orders_eu", "orders_eu")]

    def test_a_config_without_a_bucket_keeps_the_key_list_behaviour(self):
        config = _sink_config(**{"topics.dir": "raw"})
        config.pop("s3.bucket.name")

        assert get_resolver(S3_SINK).resolve_datasets(config, None) == DefaultResolver().resolve_datasets(config, None)


def _topic(name: str) -> Topic:
    return Topic(
        id=uuid.uuid4(),
        name=name,
        fullyQualifiedName=FullyQualifiedEntityName(fqn._build(MESSAGING_SERVICE, name)),
        partitions=1,
        service=EntityReference(id=uuid.uuid4(), type="messagingService"),
    )


def _container(path: str, bucket: str = BUCKET) -> Container:
    return Container(
        id=uuid.uuid4(),
        name=path,
        fullyQualifiedName=FullyQualifiedEntityName(fqn._build(STORAGE_SERVICE, bucket, path)),
        service=EntityReference(id=uuid.uuid4(), type="storageService"),
    )


def _fake_rest_client(entities: dict) -> MagicMock:
    """
    By-name lookups are exact. Search matches FQN wildcards and returns hits in index order,
    which is the order `entities` was built in. FQNs are quoted as the server stores them.
    """

    def get_by_name(entity=None, fqn=None, **_kwargs):
        found = entities.get(fqn)
        return found if isinstance(found, entity) else None

    def es_search_from_fqn(entity_type=None, fqn_search_string="", **_kwargs):
        return [
            found
            for entity_fqn, found in entities.items()
            if isinstance(found, entity_type) and fnmatch.fnmatchcase(entity_fqn, fqn_search_string)
        ] or None

    client = MagicMock()
    client.get_by_name.side_effect = get_by_name
    client.es_search_from_fqn.side_effect = es_search_from_fqn
    return client


def _storage_lineage(
    config: dict, container_paths: list[str], topics: tuple[str, ...] = TOPICS, bucket: str = BUCKET
) -> tuple[set, list[dict]]:
    """
    Run the sink's lineage the way the workflow does, against a catalog holding the topics and
    the containers at `container_paths` in `bucket`. The OpenMetadata client and the ingestion
    context are faked and the messaging service is stubbed, so dataset resolution, container
    lookup and edge construction all run for real.
    """
    pipeline = SimpleNamespace(id=SimpleNamespace(root=uuid.uuid4()))
    entities = {model_str(t.fullyQualifiedName): t for t in map(_topic, topics)}
    entities.update({model_str(c.fullyQualifiedName): c for c in (_container(p, bucket) for p in container_paths)})
    names_by_id = {str(e.id.root): e.name.root for e in entities.values()}
    entities["kafka_connect.landing"] = Pipeline.model_construct(id=pipeline.id)

    source = object.__new__(KafkaconnectSource)
    source._topics_cache = {}
    source.lineage_results = []
    source.source_config = PipelineServiceMetadataPipeline(
        lineageInformation=LineageInformation(storageServiceNames=[STORAGE_SERVICE])
    )
    source.context = MagicMock()
    source.context.get.return_value = SimpleNamespace(pipeline_service="kafka_connect", pipeline="landing")
    source._resolve_messaging_service = lambda pipeline_details: MESSAGING_SERVICE
    source.metadata = _fake_rest_client(entities)

    details = KafkaConnectPipelineDetails(name="landing", type="sink", config=config)
    results = list(source.yield_pipeline_lineage_details(details))

    assert not [r.left for r in results if r.left is not None]
    edges = {
        (names_by_id[str(r.right.edge.fromEntity.id.root)], names_by_id[str(r.right.edge.toEntity.id.root)])
        for r in results
        if r.right is not None
    }
    return edges, source.lineage_results


class TestS3SinkLineage:
    def test_default_topics_dir_links_each_topic_to_its_prefix(self):
        edges, _ = _storage_lineage(_sink_config(), ["topics/orders", "topics/payments"])

        assert edges == {("orders", "topics/orders"), ("payments", "topics/payments")}

    def test_empty_topics_dir_links_each_topic_to_its_prefix_at_the_bucket_root(self):
        edges, _ = _storage_lineage(_sink_config(**{"topics.dir": ""}), ["orders", "payments"])

        assert edges == {("orders", "orders"), ("payments", "payments")}

    def test_each_topic_links_only_to_its_own_prefix(self):
        """With per-topic containers under topics.dir, no topic is linked to another's container."""
        edges, _ = _storage_lineage(_sink_config(**{"topics.dir": "raw"}), ["raw/orders", "raw/payments"])

        assert edges == {("orders", "raw/orders"), ("payments", "raw/payments")}

    def test_a_dotted_topic_finds_its_quoted_container(self):
        """The server quotes a container name holding a dot: `s3_storage.landing-bucket."raw/prod.orders"`."""
        topics = ("prod.orders", "prod.payments")
        edges, _ = _storage_lineage(
            _sink_config(topics, **{"topics.dir": "raw"}), ["raw/prod.orders", "raw/prod.payments"], topics
        )

        assert edges == {("prod.orders", "raw/prod.orders"), ("prod.payments", "raw/prod.payments")}

    def test_a_dotted_bucket_finds_its_quoted_containers(self):
        """The server quotes a bucket name holding a dot: `s3_storage."com.example.landing".topics/orders`."""
        bucket = "com.example.landing"
        edges, _ = _storage_lineage(
            _sink_config(**{"s3.bucket.name": bucket}), ["topics/orders", "topics/payments"], bucket=bucket
        )

        assert edges == {("orders", "topics/orders"), ("payments", "topics/payments")}

    def test_another_vendors_s3_sink_class_keeps_the_key_list_behaviour(self):
        """Other S3 sinks share the simple class name but configure s3.bucket and their own layout."""
        config = {
            "connector.class": "com.spredfast.kafka.connect.s3.sink.S3SinkConnector",
            "topics": ",".join(TOPICS),
            "s3.bucket": BUCKET,
            "s3.prefix": "backup",
        }
        edges, _ = _storage_lineage(config, ["backup"])

        assert edges == {("orders", "backup"), ("payments", "backup")}

    def test_a_topic_never_takes_the_container_of_a_topic_it_prefixes(self):
        """`orders` has no container yet; `raw/orders*` would find `raw/orders_eu`."""
        topics = ("orders", "orders_eu")
        edges, results = _storage_lineage(_sink_config(topics, **{"topics.dir": "raw"}), ["raw/orders_eu"], topics)

        assert edges == {("orders_eu", "raw/orders_eu")}
        assert [r["table_fqn"] for r in results if r["status"] == "FAILED"] == ["NOT FOUND (container: raw/orders)"]

    def test_a_catalog_that_models_only_topics_dir_links_every_topic_to_it(self):
        edges, _ = _storage_lineage(_sink_config(**{"topics.dir": "raw"}), ["raw"])

        assert edges == {("orders", "raw"), ("payments", "raw")}

    def test_the_deepest_modeled_directory_wins(self):
        edges, _ = _storage_lineage(_sink_config(**{"topics.dir": "raw/kafka"}), ["raw", "raw/kafka"])

        assert edges == {("orders", "raw/kafka"), ("payments", "raw/kafka")}

    def test_a_topic_without_a_container_is_reported_and_borrows_no_other_topics(self):
        edges, results = _storage_lineage(_sink_config(**{"topics.dir": "raw"}), ["raw/orders"])

        assert edges == {("orders", "raw/orders")}
        assert [(r["status"], r["table_fqn"]) for r in results if r["status"] == "FAILED"] == [
            ("FAILED", "NOT FOUND (container: raw/payments)")
        ]


class TestKeyListStorageSinkLookup:
    def test_a_dotted_topics_dir_matches_its_quoted_container(self):
        """A sink without a per-topic resolver links every topic to topics.dir, found by its quoted name."""
        config = {
            "connector.class": "io.confluent.connect.gcs.GcsSinkConnector",
            "topics": ",".join(TOPICS),
            "gcs.bucket.name": BUCKET,
            "topics.dir": "data.v1",
        }
        edges, _ = _storage_lineage(config, ["data.v1"])

        assert edges == {("orders", "data.v1"), ("payments", "data.v1")}
