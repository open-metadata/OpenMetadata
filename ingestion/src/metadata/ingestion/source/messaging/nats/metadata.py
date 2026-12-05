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
NATS source ingestion
"""

import base64
import json
import traceback
from collections.abc import Iterable
from typing import TYPE_CHECKING

from metadata.generated.schema.api.data.createTopic import CreateTopicRequest
from metadata.generated.schema.entity.data.topic import Topic, TopicSampleData
from metadata.generated.schema.entity.services.connections.messaging.natsConnection import (
    NatsConnection,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import EntityName, FullyQualifiedEntityName, Markdown
from metadata.generated.schema.type.schema import SchemaType
from metadata.generated.schema.type.schema import Topic as TopicSchema
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.models.ometa_topic_data import OMetaTopicSampleData
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.messaging.messaging_service import (
    BrokerTopicDetails,
    MessagingServiceSource,
)
from metadata.ingestion.source.messaging.nats.connection import (
    NatsApiError,
    _raise_for_api_error,
)
from metadata.parsers.schema_parsers import schema_parser_config_registry
from metadata.utils import fqn
from metadata.utils.messaging_utils import merge_and_clean_protobuf_schema

if TYPE_CHECKING:
    from metadata.ingestion.source.messaging.nats.connection import NatsClient
from metadata.ingestion.source.messaging.nats.models import (
    NatsStreamConfig,
    NatsStreamState,
    NatsTopicMetadata,
)
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

_NATS_RETENTION_TO_CLEANUP = {
    "limits": ["delete"],
    "workqueue": ["delete"],
    "interest": ["delete"],
}

_JS_STREAM_LIST = "$JS.API.STREAM.LIST"
_JS_STREAM_MSG_GET = "$JS.API.STREAM.MSG.GET.{}"
_JS_KV_MSG_GET = "$JS.API.STREAM.MSG.GET.KV_{}"
_NS_TO_MS = 1_000_000.0
# Sequences read per stream: at least this many, and twice the sample count when that is
# larger, so gaps and binary payloads do not cap a larger sample.
_SAMPLE_SCAN_LIMIT = 100
_SAMPLE_BYTE_LIMIT = 1024 * 1024
_NO_MESSAGE_FOUND_ERROR = 10037


def _detect_schema_type(schema_text: str) -> str:
    stripped = schema_text.strip()
    if not stripped.startswith("{"):
        if ("syntax " in stripped and "message " in stripped) or (
            stripped.startswith("syntax") and ("proto2" in stripped or "proto3" in stripped)
        ):
            return SchemaType.Protobuf.value.lower()
        return SchemaType.Other.value.lower()
    try:
        parsed = json.loads(stripped)
        if isinstance(parsed, dict):
            if parsed.get("type") in ("record", "enum", "array", "fixed"):
                return SchemaType.Avro.value.lower()
            if "$schema" in parsed or "properties" in parsed:
                return "json"
    except json.JSONDecodeError:
        return SchemaType.Other.value.lower()
    return SchemaType.Other.value.lower()


class NatsSource(MessagingServiceSource):
    """
    Ingests NATS JetStream streams as OpenMetadata Topics.
    """

    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__(config, metadata)
        self.nats_client: NatsClient = self.connection
        self.generate_sample_data = self.config.sourceConfig.config.generateSampleData  # pyright: ignore[reportAttributeAccessIssue, reportOptionalMemberAccess]
        if self.generate_sample_data and self._is_sample_data_storing_globally_disabled():
            self.generate_sample_data = False

    @classmethod
    def create(
        cls,
        config_dict: dict,
        metadata: OpenMetadata,
        pipeline_name: str | None = None,
    ):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection = config.serviceConnection.root.config  # pyright: ignore[reportOptionalMemberAccess]
        if not isinstance(connection, NatsConnection):
            raise InvalidSourceException(f"Expected NatsConnection, but got {connection}")
        return cls(config, metadata)

    def get_topic_list(self) -> Iterable[BrokerTopicDetails]:  # pyright: ignore[reportIncompatibleMethodOverride]
        offset = 0
        total: int | None = None

        while total is None or offset < total:
            response = self.nats_client.request(
                _JS_STREAM_LIST,
                payload=json.dumps({"offset": offset}).encode(),
            )
            _raise_for_api_error(response, "Could not list NATS JetStream streams")

            try:
                response_offset = int(response.get("offset", offset))
                total = int(response["total"])
            except (KeyError, TypeError, ValueError) as exc:
                raise NatsApiError("NATS returned an invalid stream-list response") from exc
            if response_offset != offset:
                raise NatsApiError(f"NATS returned stream-list offset {response_offset}, expected {offset}")
            if response.get("missing"):
                raise NatsApiError(f"NATS returned an incomplete stream list: {response['missing']}")

            stream_infos = response.get("streams") or []
            for stream_info in stream_infos:
                config_data = stream_info.get("config") or {}
                state_data = stream_info.get("state") or {}
                stream_name = config_data.get("name")
                if not stream_name:
                    raise NatsApiError("NATS returned stream metadata without a stream name")
                yield BrokerTopicDetails(
                    topic_name=stream_name,
                    topic_metadata=NatsTopicMetadata(
                        name=stream_name,
                        config=NatsStreamConfig(**config_data),
                        state=NatsStreamState(**state_data),
                    ),
                )

            next_offset = response_offset + len(stream_infos)
            if not stream_infos:
                if next_offset < total:
                    raise NatsApiError("NATS returned an incomplete stream list before the reported total")
                break
            if next_offset <= offset:
                raise NatsApiError("NATS stream-list pagination did not advance")
            offset = next_offset

    def get_topic_name(self, topic_details: BrokerTopicDetails) -> str:
        return topic_details.topic_name

    def _fetch_schema_from_kv(self, stream_name: str) -> tuple | None:
        bucket = getattr(self.service_connection, "schemaKvBucket", None)
        if not bucket:
            return None
        response = self.nats_client.request(
            _JS_KV_MSG_GET.format(bucket),
            payload=json.dumps({"last_by_subj": f"$KV.{bucket}.{stream_name}"}).encode(),
        )
        error = response.get("error")
        if error:
            if error.get("err_code") == _NO_MESSAGE_FOUND_ERROR:
                return None
            _raise_for_api_error(
                response,
                f"Could not fetch schema for stream '{stream_name}' from KV bucket '{bucket}'",
            )
        if "message" not in response:
            raise NatsApiError(f"NATS returned an invalid schema response for stream '{stream_name}'")
        raw = response["message"].get("data", "")
        if not raw:
            return None
        schema_text = base64.b64decode(raw, validate=True).decode("utf-8")
        return schema_text, _detect_schema_type(schema_text)

    def _build_topic_config_params(self, config: NatsStreamConfig | None) -> dict:
        if not config:
            return {
                "replication_factor": None,
                "max_message_size": None,
                "retention_size": None,
                "cleanup_policies": None,
                "topic_config": {},
            }
        topic_config = {}
        if config.subjects:
            topic_config["subjects"] = config.subjects
        if config.storage:
            topic_config["storage"] = config.storage
        if config.retention:
            topic_config["retention"] = config.retention
        return {
            "replication_factor": config.num_replicas,
            "max_message_size": config.max_msg_size,
            "retention_size": config.max_bytes,
            "cleanup_policies": _NATS_RETENTION_TO_CLEANUP.get(config.retention, ["delete"])
            if config.retention
            else None,
            "topic_config": topic_config,
        }

    def _build_message_schema(
        self,
        kv_schema: tuple | None,
        topic_name: str,
        schema_type_map: dict,
    ) -> TopicSchema | None:
        if kv_schema is None:
            return None
        schema_text, schema_type = kv_schema
        load_parser_fn = schema_parser_config_registry.registry.get(schema_type)
        if not load_parser_fn:
            return TopicSchema(schemaText=schema_text, schemaType=SchemaType.Other, schemaFields=[])
        text_for_parsing = (
            merge_and_clean_protobuf_schema(schema_text)
            if schema_type == SchemaType.Protobuf.value.lower()
            else schema_text
        )
        schema_fields = load_parser_fn(topic_name, text_for_parsing)
        return TopicSchema(
            schemaText=schema_text,
            schemaType=schema_type_map.get(schema_type, SchemaType.Other.value),  # pyright: ignore[reportArgumentType]
            schemaFields=schema_fields if schema_fields is not None else [],
        )

    def yield_topic(self, topic_details: BrokerTopicDetails) -> Iterable[Either[CreateTopicRequest]]:
        try:
            logger.debug("Fetching topic details for NATS stream %s", topic_details.topic_name)
            metadata: NatsTopicMetadata = topic_details.topic_metadata
            schema_type_map = {k.lower(): v.value for k, v in SchemaType.__members__.items()}
            kv_schema = self._fetch_schema_from_kv(topic_details.topic_name)

            retention_ms = metadata.config.max_age / _NS_TO_MS if metadata.config and metadata.config.max_age else 0.0
            params = self._build_topic_config_params(metadata.config)

            topic = CreateTopicRequest(  # pyright: ignore[reportCallIssue]
                name=EntityName(topic_details.topic_name),
                service=FullyQualifiedEntityName(self.context.get().messaging_service),  # pyright: ignore[reportAttributeAccessIssue]
                description=Markdown(metadata.config.description)
                if metadata.config and metadata.config.description is not None
                else None,
                partitions=1,
                retentionTime=retention_ms,
                retentionSize=params["retention_size"],
                replicationFactor=params["replication_factor"],
                maximumMessageSize=params["max_message_size"],
                cleanupPolicies=params["cleanup_policies"],
            )
            if params["topic_config"]:
                topic.topicConfig = params["topic_config"]  # pyright: ignore[reportAttributeAccessIssue]

            topic.messageSchema = self._build_message_schema(kv_schema, topic_details.topic_name, schema_type_map)

            yield Either(right=topic)  # pyright: ignore[reportCallIssue]
            self.register_record(topic_request=topic)

        except Exception as exc:
            yield Either(  # pyright: ignore[reportCallIssue]
                left=StackTraceError(
                    name=topic_details.topic_name,
                    error=f"Unexpected exception yielding NATS stream [{topic_details.topic_name}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def yield_topic_sample_data(self, topic_details: BrokerTopicDetails) -> Iterable[Either[OMetaTopicSampleData]]:  # pyright: ignore[reportIncompatibleMethodOverride]
        try:
            if not self.generate_sample_data:
                return
            topic_fqn = fqn.build(
                metadata=self.metadata,
                entity_type=Topic,
                service_name=self.context.get().messaging_service,  # pyright: ignore[reportAttributeAccessIssue]
                topic_name=self.context.get().topic,  # pyright: ignore[reportAttributeAccessIssue]
            )
            topic_entity = self.metadata.get_by_name(entity=Topic, fqn=topic_fqn)  # pyright: ignore[reportArgumentType]
            if not topic_entity:
                return
            yield Either(  # pyright: ignore[reportCallIssue]
                right=OMetaTopicSampleData(
                    topic=topic_entity,
                    sample_data=TopicSampleData(messages=self._fetch_sample_messages(topic_details)),
                )
            )
        except Exception as exc:
            yield Either(  # pyright: ignore[reportCallIssue]
                left=StackTraceError(
                    name=topic_details.topic_name,
                    error=f"Error fetching sample data for NATS stream [{topic_details.topic_name}]: {exc}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _fetch_sample_messages(self, topic_details: BrokerTopicDetails) -> list[str]:
        state = topic_details.topic_metadata.state
        if not state:
            return []

        last_seq = state.last_seq
        first_seq = state.first_seq or 1
        if not last_seq:
            return []

        count = self.sample_data_count
        messages = []
        sample_bytes = 0
        scan_limit = max(_SAMPLE_SCAN_LIMIT, 2 * count)
        start_seq = max(first_seq, last_seq - scan_limit + 1)

        for seq in range(last_seq, start_seq - 1, -1):
            if len(messages) >= count:
                break
            response = self.nats_client.request(
                _JS_STREAM_MSG_GET.format(topic_details.topic_name),
                payload=json.dumps({"seq": seq}).encode(),
            )
            error = response.get("error")
            if error:
                if error.get("err_code") == _NO_MESSAGE_FOUND_ERROR:
                    continue
                _raise_for_api_error(
                    response,
                    f"Could not fetch sequence {seq} from stream '{topic_details.topic_name}'",
                )
            if "message" not in response:
                raise NatsApiError(f"NATS returned an invalid message response for stream '{topic_details.topic_name}'")
            raw = response["message"].get("data", "")
            if not raw:
                continue
            try:
                decoded_bytes = base64.b64decode(raw, validate=True)
                decoded = decoded_bytes.decode("utf-8")
            except (ValueError, UnicodeDecodeError):
                logger.debug(
                    "Skipping non-text sample at sequence %s from NATS stream %s",
                    seq,
                    topic_details.topic_name,
                )
                continue
            if sample_bytes + len(decoded_bytes) > _SAMPLE_BYTE_LIMIT:
                break
            messages.append(decoded)
            sample_bytes += len(decoded_bytes)

        return messages
