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
"""How many messages the metadata workflow samples per topic, and when it stops polling."""

import base64
import itertools
import uuid
from unittest.mock import MagicMock, patch

import pytest
from botocore.exceptions import ClientError
from cachetools import LRUCache
from confluent_kafka import KafkaException
from pydantic import ValidationError

from metadata.generated.schema.entity.data.topic import Topic
from metadata.generated.schema.metadataIngestion.messagingServiceMetadataPipeline import (
    MessagingServiceMetadataPipeline,
)
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.schema import SchemaType
from metadata.generated.schema.type.schema import Topic as MessageSchema
from metadata.ingestion.source.messaging.common_broker_source import (
    AVRO_DESERIALIZER_CACHE_SIZE,
    PROTOBUF_DECODER_CACHE_SIZE,
    PROTOBUF_SCHEMA_CACHE_SIZE,
    CommonBrokerSource,
)
from metadata.ingestion.source.messaging.kinesis.metadata import KinesisSource
from metadata.ingestion.source.messaging.messaging_service import BrokerTopicDetails, MessagingServiceSource
from metadata.ingestion.source.messaging.nats.metadata import NatsSource
from metadata.ingestion.source.messaging.nats.models import NatsStreamConfig, NatsStreamState, NatsTopicMetadata

BROKER_MODULE = "metadata.ingestion.source.messaging.common_broker_source"


def _config(**kwargs) -> MessagingServiceMetadataPipeline:
    return MessagingServiceMetadataPipeline(generateSampleData=True, **kwargs)


# ---------------------------------------------------------------- configuration


def test_sample_count_defaults_to_the_previous_fixed_sample():
    assert _config().sampleDataCount == 10


@pytest.mark.parametrize("count", [0, -1, 1001])
def test_sample_count_outside_its_bounds_is_rejected(count):
    with pytest.raises(ValidationError):
        _config(sampleDataCount=count)


# ---------------------------------------------------------------- Kafka / Redpanda


class _BrokerSource(CommonBrokerSource):
    """CommonBrokerSource wired to a scripted consumer instead of a broker and a server."""

    def __init__(self, source_config, consumer):
        self.source_config = source_config
        self.generate_sample_data = True
        self.consumer_client = consumer
        self.schema_registry_client = None
        self._avro_deserializers = LRUCache(maxsize=AVRO_DESERIALIZER_CACHE_SIZE)
        self._protobuf_schemas = LRUCache(maxsize=PROTOBUF_SCHEMA_CACHE_SIZE)
        self._protobuf_writer_schemas = LRUCache(maxsize=PROTOBUF_SCHEMA_CACHE_SIZE)
        self._protobuf_decoders = LRUCache(maxsize=PROTOBUF_DECODER_CACHE_SIZE)
        self.metadata = MagicMock()
        self.metadata.get_by_name.return_value = Topic(
            id=uuid.uuid4(),
            name="topic",
            fullyQualifiedName="svc.topic",
            service=EntityReference(id=uuid.uuid4(), type="messagingService"),
            partitions=1,
            messageSchema=MessageSchema(schemaText="", schemaType=SchemaType.JSON),
        )
        self.context = MagicMock()

    @classmethod
    def create(cls, config_dict, metadata, pipeline_name=None):
        raise NotImplementedError


def _message(value):
    msg = MagicMock()
    msg.error.return_value = None
    msg.value.return_value = value
    return msg


def _consumer_error():
    msg = MagicMock()
    msg.error.return_value.code.return_value = -1  # anything but partition EOF
    return msg


def _valid(index: int):
    return _message(f'{{"n": {index}}}'.encode())


def _endless_valid():
    return (_valid(i) for i in itertools.count())


def _consumer(*polls):
    """A consumer whose poll returns, or raises, each scripted item in turn, then times out."""
    consumer = MagicMock()
    consumer.poll.side_effect = itertools.chain(polls, itertools.repeat(None))
    return consumer


def _sample(source) -> list[str]:
    with patch(f"{BROKER_MODULE}.fqn.build", return_value="svc.topic"):
        (either,) = list(source.yield_topic_sample_data(BrokerTopicDetails(topic_name="topic", topic_metadata=None)))
    assert either.right is not None, either.left
    return either.right.sample_data.messages


def test_kafka_stops_polling_once_the_configured_count_is_collected():
    consumer = MagicMock()
    consumer.poll.side_effect = _endless_valid()
    source = _BrokerSource(_config(sampleDataCount=3), consumer)

    assert _sample(source) == ['{"n": 0}', '{"n": 1}', '{"n": 2}']
    assert consumer.poll.call_count == 3


def test_kafka_collects_more_than_the_old_fixed_sample_when_asked():
    consumer = MagicMock()
    consumer.poll.side_effect = _endless_valid()
    source = _BrokerSource(_config(sampleDataCount=25), consumer)

    assert len(_sample(source)) == 25


def test_kafka_consumer_errors_do_not_count_as_sampled_messages():
    consumer = _consumer(*[_consumer_error() for _ in range(5)], *[_valid(i) for i in range(10)])
    source = _BrokerSource(_config(), consumer)

    assert len(_sample(source)) == 10


def test_kafka_poll_exceptions_do_not_count_as_sampled_messages():
    consumer = _consumer(KafkaException("transient"), KafkaException("transient"), *[_valid(i) for i in range(10)])
    source = _BrokerSource(_config(), consumer)

    assert len(_sample(source)) == 10


def test_kafka_stops_after_repeated_poll_exceptions():
    consumer = MagicMock()
    consumer.poll.side_effect = KafkaException("broker unreachable")
    source = _BrokerSource(_config(), consumer)

    assert _sample(source) == []
    assert consumer.poll.call_count == 3
    consumer.unsubscribe.assert_called_once()


def test_kafka_skips_tombstones_and_undecodable_messages_without_counting_them():
    consumer = _consumer(
        _message(None),
        _message(b"\xff\xfe\x00binary"),
        _message(None),
        *[_valid(i) for i in range(10)],
    )
    source = _BrokerSource(_config(), consumer)

    messages = _sample(source)

    assert messages == [f'{{"n": {i}}}' for i in range(10)]


def test_kafka_sparse_topic_returns_what_is_available():
    consumer = _consumer(*[_valid(i) for i in range(4)])
    source = _BrokerSource(_config(), consumer)

    assert len(_sample(source)) == 4
    # The fifth poll timed out: the deadline has passed, so polling ends there.
    assert consumer.poll.call_count == 5


def test_kafka_empty_topic_stops_at_the_deadline():
    consumer = _consumer()
    source = _BrokerSource(_config(), consumer)

    assert _sample(source) == []
    assert consumer.poll.call_count == 1
    (timeout,) = consumer.poll.call_args.kwargs.values()
    assert 0 < timeout <= 10


def test_kafka_deadline_bounds_a_topic_that_keeps_producing():
    consumer = MagicMock()
    consumer.poll.side_effect = _endless_valid()
    source = _BrokerSource(_config(sampleDataCount=1000), consumer)
    clock = itertools.count(start=0, step=4)  # every reading is four seconds later

    with patch(f"{BROKER_MODULE}.time.monotonic", side_effect=lambda: next(clock)):
        messages = _sample(source)

    # Deadline at t=10; polls start at t=4 and t=8, the check at t=12 ends sampling.
    assert len(messages) == 2


def test_kafka_subscribe_failure_is_reported_and_stores_an_empty_sample():
    consumer = _consumer()
    consumer.subscribe.side_effect = KafkaException("no such topic")
    source = _BrokerSource(_config(), consumer)

    with patch(f"{BROKER_MODULE}.fqn.build", return_value="svc.topic"):
        error, stored = list(
            source.yield_topic_sample_data(BrokerTopicDetails(topic_name="topic", topic_metadata=None))
        )

    assert "no such topic" in error.left.error
    assert stored.right.sample_data.messages == []
    consumer.poll.assert_not_called()
    consumer.unsubscribe.assert_called_once()


# ---------------------------------------------------------------- Kinesis


def _record(text: str) -> dict:
    return {"Data": base64.b64encode(text.encode())}


def _kinesis(source_config, pages_by_shard):
    """KinesisSource over a client that serves the scripted get_records pages of each shard."""
    with patch.object(MessagingServiceSource, "__init__", lambda self, *a, **kw: None):
        source = KinesisSource.__new__(KinesisSource)
    source.source_config = source_config
    client = MagicMock()
    client.get_shard_iterator.side_effect = lambda **kw: {"ShardIterator": f"{kw['ShardId']}:0"}

    def get_records(ShardIterator, Limit=None):  # noqa: N803 - boto3 keyword names
        shard, page = ShardIterator.split(":")
        pages = pages_by_shard[shard]
        records = pages[int(page)] if int(page) < len(pages) else []
        if Limit is not None:
            records = records[:Limit]
        return {
            "Records": records,
            "NextShardIterator": f"{shard}:{int(page) + 1}",
            "MillisBehindLatest": 0 if int(page) + 1 >= len(pages) else 1000,
        }

    client.get_records.side_effect = get_records
    source.kinesis = client
    return source


def test_kinesis_asks_for_and_keeps_only_the_configured_count():
    source = _kinesis(_config(), {"s1": [[_record(str(i)) for i in range(50)]]})

    messages = source._get_sample_data("stream", ["s1"]).messages

    assert messages == [str(i) for i in range(10)]
    assert source.kinesis.get_records.call_args.kwargs["Limit"] == 10


def test_kinesis_reads_further_shards_until_the_count_is_reached():
    source = _kinesis(
        _config(),
        {"s1": [[_record(f"a{i}") for i in range(4)]], "s2": [[_record(f"b{i}") for i in range(10)]]},
    )

    messages = source._get_sample_data("stream", ["s1", "s2"]).messages

    assert messages == [f"a{i}" for i in range(4)] + [f"b{i}" for i in range(6)]


def test_kinesis_does_not_open_further_shards_once_the_count_is_reached():
    source = _kinesis(_config(sampleDataCount=3), {"s1": [[_record(str(i)) for i in range(5)]], "s2": [[_record("b")]]})

    assert source._get_sample_data("stream", ["s1", "s2"]).messages == ["0", "1", "2"]
    source.kinesis.get_shard_iterator.assert_called_once()


def test_kinesis_read_failure_returns_the_records_already_read():
    source = _kinesis(_config(), {"s1": [[_record("a")]], "s2": []})
    source.kinesis.get_shard_iterator.side_effect = [{"ShardIterator": "s1:0"}, Exception("throttled")]

    assert source._get_sample_data("stream", ["s1", "s2"]).messages == ["a"]


def test_kinesis_keeps_a_shard_s_earlier_pages_when_a_later_read_fails():
    source = _kinesis(_config(), {"s1": [[_record("a")], [_record("b")]]})
    read_page = source.kinesis.get_records.side_effect

    def throttled_on_second_page(ShardIterator, Limit=None):  # noqa: N803 - boto3 keyword names
        if ShardIterator.endswith(":1"):
            raise ClientError({"Error": {"Code": "ProvisionedThroughputExceededException"}}, "GetRecords")
        return read_page(ShardIterator=ShardIterator, Limit=Limit)

    source.kinesis.get_records.side_effect = throttled_on_second_page

    assert source._get_sample_data("stream", ["s1"]).messages == ["a"]


def test_kinesis_follows_empty_pages_at_the_start_of_a_shard():
    source = _kinesis(_config(sampleDataCount=2), {"s1": [[], [], [_record("x"), _record("y")]]})

    assert source._get_sample_data("stream", ["s1"]).messages == ["x", "y"]


def test_kinesis_stops_following_a_shard_once_it_is_caught_up():
    source = _kinesis(_config(), {"s1": [[_record("only")]]})

    assert source._get_sample_data("stream", ["s1"]).messages == ["only"]
    assert source.kinesis.get_records.call_count == 1


def test_kinesis_bounds_the_pages_read_from_a_shard_that_stays_empty():
    source = _kinesis(_config(), {"s1": [[] for _ in range(100)]})

    assert source._get_sample_data("stream", ["s1"]).messages == []
    assert source.kinesis.get_records.call_count == 5


# ---------------------------------------------------------------- NATS


def _nats(source_config, last_seq: int):
    with patch.object(MessagingServiceSource, "__init__", lambda self, *a, **kw: None):
        source = NatsSource.__new__(NatsSource)
    source.source_config = source_config
    source.nats_client = MagicMock()
    source.nats_client.request.side_effect = lambda subject, payload: {
        "message": {"data": base64.b64encode(f"m{payload.decode()}".encode()).decode()}
    }
    details = BrokerTopicDetails(
        topic_name="stream",
        topic_metadata=NatsTopicMetadata(
            name="stream",
            config=NatsStreamConfig(),
            state=NatsStreamState(messages=last_seq, first_seq=1, last_seq=last_seq),
        ),
    )
    return source, details


def test_nats_samples_the_configured_count():
    source, details = _nats(_config(sampleDataCount=25), last_seq=40)

    assert len(source._fetch_sample_messages(details)) == 25
    assert source.nats_client.request.call_count == 25


def test_nats_keeps_the_previous_sample_size_by_default():
    source, details = _nats(_config(), last_seq=40)

    assert len(source._fetch_sample_messages(details)) == 10


def test_nats_scan_grows_with_a_count_above_the_default_scan_window():
    source, details = _nats(_config(sampleDataCount=150), last_seq=500)

    assert len(source._fetch_sample_messages(details)) == 150
