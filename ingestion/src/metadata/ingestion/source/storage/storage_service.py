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
Base class for ingesting Object Storage services
"""

import json
import re
import traceback
from abc import ABC, abstractmethod
from collections.abc import Callable, Iterable
from contextlib import closing
from typing import Annotated, Any, cast

from pydantic import Field

from metadata.domain.tags import TagCanonicalizer, TagDefinition, TagRegistry
from metadata.generated.schema.api.data.createContainer import CreateContainerRequest
from metadata.generated.schema.entity.data.container import Container
from metadata.generated.schema.entity.data.table import Column as TableColumn
from metadata.generated.schema.entity.data.table import ColumnName
from metadata.generated.schema.entity.services.ingestionPipelines.status import StackTraceError
from metadata.generated.schema.entity.services.storageService import (
    StorageConnection,
    StorageService,
)
from metadata.generated.schema.metadataIngestion.storage.containerMetadataConfig import (
    MetadataEntry,
    PartitionColumn,
)
from metadata.generated.schema.metadataIngestion.storage.manifestMetadataConfig import (
    ManifestMetadataConfig,
)
from metadata.generated.schema.metadataIngestion.storageServiceMetadataPipeline import (
    NoMetadataConfigurationSource,
    StorageServiceMetadataPipeline,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.tagLabel import TagLabel
from metadata.ingestion.api.delete import delete_entity_from_source
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import Source
from metadata.ingestion.api.topology_runner import PerSourceState, TopologyRunnerMixin
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.topology import (
    NodeStage,
    ServiceTopology,
    TopologyNode,
)
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.connections import (
    close_on_failure,
    create_connection,
    get_connection,
    run_test_connection,
    test_connection_common,
)
from metadata.readers.dataframe.models import DatalakeTableSchemaWrapper
from metadata.readers.dataframe.reader_factory import SupportedTypes
from metadata.readers.models import ConfigSource
from metadata.utils import fqn
from metadata.utils.datalake.datalake_utils import (
    infer_file_columns,
)
from metadata.utils.entity_reference import require_entity_reference_id
from metadata.utils.helpers import retry_with_docker_host
from metadata.utils.logger import ingestion_logger
from metadata.utils.path_pattern import (
    MAX_SAMPLE_FILES,
    detect_hive_partitions,
    extract_static_prefix,
    group_files_by_table,
    infer_structure_format,
    pattern_to_regex,
    pick_sample_keys,
    sample_key_candidates,
    sample_key_groups,
)
from metadata.utils.schema_inference import NO_LIMITS, InferenceLimits, InferenceReport
from metadata.utils.storage_metadata_config import (
    StorageMetadataConfigException,
    get_manifest,
)
from metadata.utils.storage_utils import DEFAULT_EXCLUDE_SEGMENTS, is_excluded_artifact

logger = ingestion_logger()


def _fallback_samples(keys: Iterable[str]) -> tuple[list[str], list[str]]:
    """Keep extensionless parts ahead of ambiguous exports, excluding logs and other known formats."""
    parts, other = [], []
    for key in keys:
        leaf = key.rsplit(KEY_SEPARATOR, 1)[-1].lower().removesuffix(".gz")
        if "." not in leaf and leaf.startswith("part-"):
            parts.append(key)
        # Rotated and compressed logs (debug.log.1.gz, debug.LOG.zip) can contain valid JSON.
        elif {"log", "ndjson"}.isdisjoint(leaf.split(".")[1:]) and infer_structure_format(key) is None:
            other.append(key)
    return parts, other


def iter_schema_sample_keys(
    source: "StorageServiceSource",
    bucket_name: str,
    prefix: str,
    structure_format: str | None,
    fetch_batch: Callable[[str | None], tuple[Iterable[tuple[str | None, int | None]], str | None]],
    max_batches: int,
) -> Iterable[str]:
    """Select samples from bounded listing batches and fetch later batches only on demand."""
    continuation = None
    found_files = False
    found_samples = False
    seen_format_match = False
    deferred: list[str] = []
    try:
        for _ in range(max_batches):
            objects, continuation = fetch_batch(continuation)
            eligible: list[str] = []
            empty: list[str] = []
            for key, size in objects:
                if not key or key.endswith(KEY_SEPARATOR) or is_excluded_artifact(key):
                    continue
                if size == 0:
                    empty.append(key)
                else:
                    found_files = True
                    eligible.append(key)

            # Empty exports identify the format even though they cannot supply columns.
            # Once a match exists, a later log must not define the table's schema.
            exact, compatible = sample_key_groups(eligible, structure_format)
            seen_format_match = seen_format_match or bool(
                exact or compatible or sample_key_candidates(empty, structure_format, allow_fallback=False)
            )
            if seen_format_match:
                matched = set(exact + compatible)
                parts, other = _fallback_samples(key for key in eligible if key not in matched)
                samples = pick_sample_keys(exact, compatible, parts)
                # A custom suffix can be an export or a sidecar. Try stronger candidates across batches first.
                if other and len(samples) < MAX_SAMPLE_FILES:
                    deferred.extend(pick_sample_keys(other)[: MAX_SAMPLE_FILES - len(samples)])
            else:
                samples = pick_sample_keys(eligible)
            if samples:
                found_samples = True
                yield from samples
            if not continuation:
                break
        if deferred:
            found_samples = True
            yield from deferred
        # A successful read stops the iterator before this point. A suffix filter can
        # exclude every sample even when the listing confirms the prefix still has files.
        if continuation or found_files:
            service = getattr(source.context.get(), "objectstore_service")  # noqa: B009
            # Deleting an unregistered bucket can recursively delete a protected child.
            source._required_sample_fqns.add(fqn._build(service, bucket_name))
            child = fqn._build(service, bucket_name, prefix.strip(KEY_SEPARATOR))
            if continuation:
                source._required_sample_fqns.add(child)
                source.status.warning(
                    f"{bucket_name}/{prefix.rstrip(KEY_SEPARATOR)}",
                    f"Stopped schema sampling after {max_batches} listing batches while more objects remained.",
                )
            else:
                source._protected_sample_fqns.add(child)
    except Exception:
        logger.debug(traceback.format_exc())
        source._listing_incomplete = True
        logger.warning("Error when trying to list objects in bucket %s at prefix %s", bucket_name, prefix)
        return

    if not found_samples:
        logger.warning("No sample files found in %s with %s extension", prefix, structure_format)


KEY_SEPARATOR = "/"
OPENMETADATA_TEMPLATE_FILE_NAME = "openmetadata.json"

# Safety limit for the number of keys scanned per glob entry.
MAX_KEYS_PER_GLOB = 100_000

# Re-export for backwards compatibility with tests that import from here.
DEFAULT_EXCLUDE_PATHS = DEFAULT_EXCLUDE_SEGMENTS

_GLOB_CHARS = ("*", "?")


def has_glob(path: str) -> bool:
    """Return True if path contains a supported glob wildcard (``*``,
    ``**``, or ``?``). Bracket character classes (``[abc]``) are not
    implemented by ``pattern_to_regex`` and are treated as literal
    characters so paths containing ``[`` aren't misclassified as globs.
    """
    return any(c in path for c in _GLOB_CHARS)


class StorageServiceTopology(ServiceTopology):
    """
    Defines the hierarchy in Messaging Services.
    service -> container -> container -> container...
    """

    root: Annotated[TopologyNode, Field(description="Root node for the topology")] = TopologyNode(
        producer="get_services",
        stages=[
            NodeStage(
                type_=StorageService,
                context="objectstore_service",
                processor="yield_create_request_objectstore_service",
                overwrite=False,
                must_return=True,
            ),
        ],
        children=["container"],
        post_process=["mark_containers_as_deleted"],
    )

    container: Annotated[TopologyNode, Field(description="Container Processing Node")] = TopologyNode(
        producer="get_containers",
        stages=[
            NodeStage(
                type_=OMetaTagAndClassification,
                context=None,
                processor="yield_tag_details",
                nullable=True,
                store_all_in_context=False,
            ),
            NodeStage(
                type_=Container,
                context="container",
                processor="yield_container_details",
                consumer=["objectstore_service"],
                nullable=True,
            ),
        ],
    )


def _resolve_partitioning(
    entry: MetadataEntry, table_root: str, file_keys: list[str]
) -> tuple[list[PartitionColumn] | None, bool]:
    """Partition columns and isPartitioned for one glob-matched table root."""
    partition_columns = None
    is_partitioned = bool(entry.isPartitioned)
    if entry.partitionColumns:
        # Explicit partition columns are already lightweight
        # PartitionColumn objects — pass through unchanged.
        partition_columns = list(entry.partitionColumns)
        is_partitioned = True
    elif entry.autoPartitionDetection:
        detected = detect_hive_partitions(file_keys, table_root) or []
        # detect_hive_partitions returns full Column objects; the
        # manifest stores the lightweight PartitionColumn shape.
        partition_columns = [
            PartitionColumn(
                name=col.name.root,
                dataType=col.dataType,
                dataTypeDisplay=col.dataTypeDisplay,
                description=col.description.root if col.description else None,
            )
            for col in detected
        ] or None
        has_subdirs = any(
            KEY_SEPARATOR in k[len(table_root) :].lstrip(KEY_SEPARATOR).rsplit(KEY_SEPARATOR, 1)[0]
            for k in file_keys
            if k.startswith(table_root)
        )
        is_partitioned = bool(partition_columns) or has_subdirs
    if entry.partitionFolderPattern and not is_partitioned:
        is_partitioned = any(KEY_SEPARATOR in k[len(table_root) :].lstrip(KEY_SEPARATOR) for k in file_keys)
    return partition_columns, is_partitioned


class StorageServiceSource(TopologyRunnerMixin, Source, ABC):
    """
    Base class for Object Store Services.
    It implements the topology and context.
    """

    source_config: StorageServiceMetadataPipeline
    config: WorkflowSource
    metadata: OpenMetadata
    # Big union of types we want to fetch dynamically
    service_connection: StorageConnection.model_fields["config"].annotation  # noqa: F821

    topology = StorageServiceTopology()
    container_source_state = PerSourceState(set)
    _required_sample_fqns = PerSourceState(set)
    _protected_sample_fqns = PerSourceState(set)

    global_manifest: ManifestMetadataConfig | None

    @property
    def tags_registry(self) -> TagRegistry:
        """Per-source registry for tag definitions and container labels."""
        instance_dict = vars(self)
        cached = instance_dict.get("tags_registry")
        if cached is not None:
            return cached
        return instance_dict.setdefault("tags_registry", TagRegistry(metadata=self.metadata))

    @property
    def tag_canonicalizer(self) -> TagCanonicalizer:
        """Per-source canonicalizer for tag and classification names."""
        instance_dict = vars(self)
        cached = instance_dict.get("tag_canonicalizer")
        if cached is not None:
            return cached
        return instance_dict.setdefault("tag_canonicalizer", TagCanonicalizer(metadata=self.metadata))

    @retry_with_docker_host()
    def __init__(
        self,
        config: WorkflowSource,
        metadata: OpenMetadata,
    ):
        super().__init__()
        self.config = config
        self.metadata = metadata
        # Set when a bucket listing failed or was truncated mid-run. The container
        # source state then misses live containers, so deletion must be skipped.
        # Every listing path sets it on failure: ADR:2026-12-02-a-storage-run-with-an-incomplete-listing-deletes-no-containers
        self._listing_incomplete: bool = False
        self.service_connection = self.config.serviceConnection.root.config
        self.source_config: StorageServiceMetadataPipeline = self.config.sourceConfig.config
        self.inference_limits = InferenceLimits.from_source_config(self.source_config)
        self._connection = create_connection(self.service_connection)
        self.connection = self._connection.client if self._connection else get_connection(self.service_connection)

        # Flag the connection for the test connection
        self.connection_obj = self.connection
        with close_on_failure(self._connection):
            self.test_connection()

        # Try to get the global manifest
        self.global_manifest: ManifestMetadataConfig | None = self.get_manifest_file()

    @property
    def name(self) -> str:
        return self.service_connection.type.name

    def get_manifest_file(self) -> ManifestMetadataConfig | None:
        if self.source_config.storageMetadataConfigSource and not isinstance(
            self.source_config.storageMetadataConfigSource,
            NoMetadataConfigurationSource,
        ):
            try:
                return get_manifest(self.source_config.storageMetadataConfigSource)
            except StorageMetadataConfigException as exc:
                logger.warning(f"Could not get global manifest due to [{exc}]")
        return None

    def _load_metadata_file(self, bucket_name: str):  # pylint: disable=unused-argument
        """Load the per-bucket openmetadata.json manifest.

        Override per provider (S3/GCS/Azure). Default returns None so the
        resolution logic falls back to the next source.
        """
        return None  # noqa: RET501

    def _parsed_default_manifest(self) -> ManifestMetadataConfig | None:
        """Parse the ``defaultManifest`` JSON string from the pipeline
        config. Cached on first use; returns ``None`` if unset or invalid.

        Errors are distinguished so users know why the fallback didn't apply:

        - Empty / not set → silently None
        - JSON syntax error → WARNING with line/column
        - Schema validation error → WARNING with per-field details
        """
        if hasattr(self, "_default_manifest_cache"):
            return self._default_manifest_cache

        raw = getattr(self.source_config, "defaultManifest", None)
        parsed: ManifestMetadataConfig | None = None
        if raw and isinstance(raw, str) and raw.strip():
            try:
                payload = json.loads(raw)
            except json.JSONDecodeError as exc:
                msg = (
                    f"defaultManifest is not valid JSON "
                    f"(line {exc.lineno}, column {exc.colno}): {exc.msg}. "
                    f"Fallback manifest will be ignored."
                )
                logger.warning(msg)
                if hasattr(self, "status") and hasattr(self.status, "warning"):
                    self.status.warning("defaultManifest", msg)
                payload = None

            if payload is not None:
                try:
                    parsed = ManifestMetadataConfig.model_validate(payload)
                except ValueError as exc:
                    # Pydantic ValidationError subclasses ValueError in v2.
                    details = str(exc).replace("\n", " | ")
                    msg = (
                        f"defaultManifest JSON does not match the expected "
                        f"manifest schema: {details}. Fallback manifest "
                        f"will be ignored."
                    )
                    logger.warning(msg)
                    if hasattr(self, "status") and hasattr(self.status, "warning"):
                        self.status.warning("defaultManifest", msg)

        self._default_manifest_cache = parsed
        return parsed

    def _resolve_manifest_entries(self, bucket_name: str) -> list[MetadataEntry]:
        """Resolve manifest entries for a bucket using this precedence:

        1. Global manifest (``storageMetadataConfigSource``), filtered to
           entries whose ``containerName`` matches this bucket.
        2. The bucket's own ``openmetadata.json`` file, if present.
        3. The pipeline config's ``defaultManifest`` (fallback), filtered
           to entries matching this bucket.

        Returns an empty list if no source yields entries.
        """
        if self.global_manifest:
            entries = self._manifest_entries_to_metadata_entries_by_container(
                container_name=bucket_name, manifest=self.global_manifest
            )
            if entries:
                return entries

        bucket_config = self._load_metadata_file(bucket_name=bucket_name)
        if bucket_config and bucket_config.entries:
            return list(bucket_config.entries)

        default_manifest = self._parsed_default_manifest()
        if default_manifest and default_manifest.entries:
            entries = self._manifest_entries_to_metadata_entries_by_container(
                container_name=bucket_name, manifest=default_manifest
            )
            if entries:
                logger.info(
                    f"Using defaultManifest from pipeline config for bucket "
                    f"'{bucket_name}' (no bucket manifest file found)."
                )
                return entries

        return []

    @abstractmethod
    def get_containers(self) -> Iterable[Any]:
        """
        Retrieve all containers for the service
        """

    @abstractmethod
    def yield_create_container_requests(self, container_details: Any) -> Iterable[Either[CreateContainerRequest]]:
        """Generate the create container requests based on the received details"""

    def close(self):
        if self._connection is not None:
            self._connection.close()

    def get_services(self) -> Iterable[WorkflowSource]:
        yield self.config

    def prepare(self):
        """By default, nothing needs to be taken care of when loading the source"""

    def yield_container_tags(self, container_details: Any) -> Iterable[Either[OMetaTagAndClassification]]:
        """
        From topology. To be run for each container
        """

    def yield_tag_details(self, container_details: Any) -> Iterable[Either[OMetaTagAndClassification]]:
        """Publish tag definitions before creating the container."""
        completed = False
        try:
            if self.source_config.includeTags:
                yield from self.yield_container_tags(container_details) or []
                with closing(self.tags_registry.drain()) as definitions:
                    for record in definitions:
                        yield Either(right=record, left=None)
            completed = True
        finally:
            if not completed and container_details.container_fqn:
                self.tags_registry.clear_scope(container_details.container_fqn)

    def register_tag(
        self, *, entity_fqn: str, definition: TagDefinition
    ) -> Iterable[Either[OMetaTagAndClassification]]:
        """Resolve and attach a definition, yielding individual registration failures."""
        if not definition.tag_name or not definition.tag_name.strip():
            return
        if not (
            fqn.is_valid_entity_name(definition.classification_name) and fqn.is_valid_entity_name(definition.tag_name)
        ):
            logger.warning(
                "%s: Skipped invalid tag %r in classification %r",
                entity_fqn,
                definition.tag_name,
                definition.classification_name,
            )
            return
        try:
            tag = self.tag_canonicalizer.resolve(
                classification_name=definition.classification_name,
                tag_name=definition.tag_name,
                classification_description=definition.classification_description,
                tag_description=definition.tag_description,
            )
            self.tags_registry.define(tag)
            self.tags_registry.attach(entity_fqn=entity_fqn, tag=tag)
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name="Tags and Classifications",
                    error=f"Failed to register tag [{definition.tag_name}] due to [{exc}]",
                    stackTrace=traceback.format_exc(),
                ),
                right=None,
            )

    def get_tag_by_fqn(self, entity_fqn: str | None) -> list[TagLabel] | None:
        """Return the labels attached to the current container."""
        return (self.tags_registry.labels_for(entity_fqn) or None) if entity_fqn else None

    def yield_container_details(self, container_details: Any) -> Iterable[Either[CreateContainerRequest]]:
        """Create the container and release its tag attachments when consumed."""
        try:
            yield from self.yield_create_container_requests(container_details)
        finally:
            if container_details.container_fqn:
                self.tags_registry.clear_scope(container_details.container_fqn)

    def register_record(self, container_request: CreateContainerRequest) -> None:
        """
        Mark the container record as scanned and update
        the storage_source_state
        """
        parent_container = None
        if container_request.parent:
            parent_id = require_entity_reference_id(container_request.parent, "Parent container")
            parent = cast(
                "Container",
                self.metadata.get_by_id(entity=Container, entity_id=parent_id, nullable=False),
            )
            if parent.fullyQualifiedName is None:
                raise ValueError(f"Parent container {parent_id.root} must include fullyQualifiedName")
            parent_container = parent.fullyQualifiedName.root
        container_fqn = fqn.build(
            self.metadata,
            entity_type=Container,
            service_name=self.context.get().objectstore_service,
            parent_container=parent_container,
            container_name=fqn.quote_name(container_request.name.root),
        )

        self.container_source_state.add(container_fqn)

    def test_connection(self) -> None:
        if self._connection is not None:
            run_test_connection(self.metadata, self._connection)
        else:
            test_connection_common(self.metadata, self.connection_obj, self.service_connection)

    def mark_containers_as_deleted(self) -> Iterable[Either[DeleteEntity]]:
        """Mark containers missing from this run as deleted, unless a listing was incomplete"""
        if not self.source_config.markDeletedContainers:
            return
        if self._listing_incomplete:
            logger.warning("Skipping container deletion because a bucket listing failed or stopped early.")
        elif not self._required_sample_fqns.issubset(self.container_source_state):
            logger.warning("Skipping container deletion because a sampled bucket or capped prefix was not registered.")
        else:
            # Protection must not count as registration for a capped sample of the same prefix.
            live_fqns = self.container_source_state
            if self._protected_sample_fqns:
                live_fqns = live_fqns | self._protected_sample_fqns
            yield from delete_entity_from_source(
                metadata=self.metadata,
                entity_type=Container,
                entity_source_state=live_fqns,
                recursive=self.source_config.markDeletedContainers,
                params={"service": self.context.get().objectstore_service},
            )

    def yield_create_request_objectstore_service(self, config: WorkflowSource):
        yield Either(right=self.metadata.get_create_service_from_source(entity=StorageService, config=config))

    @staticmethod
    def _manifest_entries_to_metadata_entries_by_container(
        container_name: str, manifest: ManifestMetadataConfig
    ) -> list[MetadataEntry]:
        """
        Convert manifest entries (which have an extra bucket property) to bucket-level metadata entries, filtered by
        a given bucket. Wildcard-related fields are preserved so downstream
        glob expansion can use them.
        """
        return [
            MetadataEntry(
                dataPath=entry.dataPath,
                structureFormat=entry.structureFormat,
                isPartitioned=entry.isPartitioned,
                partitionColumns=(
                    [pc.model_dump() for pc in entry.partitionColumns] if entry.partitionColumns else None
                ),
                separator=entry.separator,
                depth=entry.depth,
                unstructuredFormats=entry.unstructuredFormats,
                unstructuredData=entry.unstructuredData,
                autoPartitionDetection=entry.autoPartitionDetection,
                partitionFolderPattern=entry.partitionFolderPattern,
                excludePaths=entry.excludePaths,
                excludePatterns=entry.excludePatterns,
            )
            for entry in manifest.entries
            if entry.containerName == container_name
        ]

    @staticmethod
    def _get_sample_file_prefix(metadata_entry: MetadataEntry) -> str | None:
        """
        Return a prefix if we have structure data to read
        """
        # Adding the ending separator so that we only read files from the right directory, for example:
        # if we have files in `transactions/*` and `transactions_old/*`, only passing the prefix as
        # `transactions` would list files for both directories. We need the prefix to be `transactions/`.
        result = f"{metadata_entry.dataPath.strip(KEY_SEPARATOR)}{KEY_SEPARATOR}"
        if not metadata_entry.structureFormat:
            logger.warning(f"Ignoring un-structured metadata entry {result}")
            return None
        return result

    @staticmethod
    def extract_column_definitions(
        bucket_name: str,
        sample_key: str,
        config_source: ConfigSource,
        client: Any,
        metadata_entry: MetadataEntry,
        session: Any = None,
        *,
        limits: InferenceLimits = NO_LIMITS,
        report: InferenceReport | None = None,
    ) -> list[TableColumn]:
        """Use the same bounded file inference as the data lake table source."""
        return infer_file_columns(
            config_source=config_source,
            client=client,
            file_fqn=DatalakeTableSchemaWrapper(
                key=sample_key,
                bucket_name=bucket_name,
                file_extension=SupportedTypes(metadata_entry.structureFormat),
                separator=metadata_entry.separator,
            ),
            session=session,
            limits=limits,
            report=report,
        )

    @staticmethod
    def _partition_columns_to_table_columns(
        partition_columns: list[PartitionColumn] | None,
    ) -> list[TableColumn]:
        """Convert lightweight manifest PartitionColumn entries into full
        table Column objects expected by ContainerDataModel."""
        if not partition_columns:
            return []
        return [
            TableColumn(
                name=ColumnName(pc.name),
                dataType=pc.dataType,
                dataTypeDisplay=pc.dataTypeDisplay,
                description=pc.description,
            )
            for pc in partition_columns
        ]

    def _get_columns(
        self,
        container_name: str,
        sample_key: str,
        metadata_entry: MetadataEntry,
        config_source: ConfigSource,
        client: Any,
        session: Any = None,
    ) -> list[TableColumn] | None:
        """Single-sample entry point, still called by the Collate ADLS connector"""
        return self._get_columns_from_samples(
            container_name, [sample_key], metadata_entry, config_source, client, session
        )

    def _get_columns_from_samples(
        self,
        container_name: str,
        sample_keys: Iterable[str],
        metadata_entry: MetadataEntry,
        config_source: ConfigSource,
        client: Any,
        session: Any = None,
    ) -> list[TableColumn] | None:
        """Partition columns plus the columns of the first sample file that yields any"""
        extracted_cols: list[TableColumn] = []
        read_errors: list[Exception] = []
        attempted_keys: list[str] = []
        for sample_key in sample_keys:
            attempted_keys.append(sample_key)
            inference_report = InferenceReport()
            try:
                extracted_cols = (
                    self.extract_column_definitions(
                        container_name,
                        sample_key,
                        config_source,
                        client,
                        metadata_entry,
                        session,
                        limits=self.inference_limits,
                        report=inference_report,
                    )
                    or []
                )
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning("Could not infer columns from [%s/%s]: %s", container_name, sample_key, exc)
                read_errors.append(exc)
                extracted_cols = []
            inference_report.emit(self.status, f"{container_name}/{sample_key}", self.inference_limits)
            if extracted_cols:
                break
        if read_errors and len(read_errors) == len(attempted_keys):
            # every sample failed to parse: surface it the way a single-file read failure always was
            raise read_errors[-1]
        if not extracted_cols:
            self.status.warning(
                f"{container_name}/{metadata_entry.dataPath.strip(KEY_SEPARATOR)}",
                f"No columns could be inferred from the sampled files {attempted_keys}; they may be empty",
            )
        partition_cols = self._partition_columns_to_table_columns(metadata_entry.partitionColumns)
        return partition_cols + extracted_cols

    def list_keys(self, bucket_name: str, prefix: str) -> Iterable[tuple[str, int]]:
        """List (key, size_bytes) pairs for files under prefix.

        Must be overridden by each provider to enable glob-style
        ``dataPath`` expansion. Implemented for S3 and GCS; on providers
        without an override, glob patterns log a warning and match
        nothing (literal paths still work).

        Returns an empty iterable by default so providers that have
        not yet implemented listing degrade gracefully.
        """
        return []

    def expand_entry(self, bucket_name: str, entry: MetadataEntry) -> Iterable[MetadataEntry]:
        """Expand a manifest entry whose dataPath is a glob pattern into
        one or more concrete MetadataEntry objects (one per matched logical
        table, or one per matched file when unstructuredData is true).

        Literal-path entries pass through unchanged, so existing manifests
        keep working exactly as before.
        """
        if not has_glob(entry.dataPath):
            yield entry
            return

        pattern = entry.dataPath
        static_prefix = extract_static_prefix(pattern)
        compiled_regex = pattern_to_regex(pattern)
        exclude_paths = set(entry.excludePaths) if entry.excludePaths is not None else DEFAULT_EXCLUDE_PATHS
        exclude_regexes = [pattern_to_regex(ep) for ep in (entry.excludePatterns or [])]
        partition_folder_regex = re.compile(entry.partitionFolderPattern) if entry.partitionFolderPattern else None

        matched: list[tuple[str, int]] = []
        scanned = 0
        for key, size in self.list_keys(bucket_name, static_prefix):
            scanned += 1
            if scanned > MAX_KEYS_PER_GLOB:
                self._listing_incomplete = True
                logger.warning(
                    "Glob '%s' scanned %s keys in bucket '%s' without completing. Stopping to avoid "
                    "excessive API usage, and skipping container deletion for this run — narrow the pattern.",
                    pattern,
                    f"{MAX_KEYS_PER_GLOB:,}",
                    bucket_name,
                )
                break
            if set(key.split(KEY_SEPARATOR)) & exclude_paths:
                continue
            if any(er.match(key) for er in exclude_regexes):
                continue
            if compiled_regex.match(key):
                matched.append((key, size))

        if not matched:
            logger.info(
                "No files matched glob '%s' in bucket '%s'. If this is unexpected, verify that "
                "glob dataPath is supported on your storage provider (S3 and GCS only).",
                pattern,
                bucket_name,
            )
            return

        if entry.unstructuredData:
            for key, _ in matched:
                yield MetadataEntry(
                    dataPath=key,
                    structureFormat=None,
                    separator=entry.separator,
                    isPartitioned=False,
                    partitionColumns=None,
                    unstructuredFormats=None,
                    unstructuredData=True,
                    depth=0,
                )
            return

        for table_root, files in group_files_by_table(matched, partition_folder_regex).items():
            container_name = table_root.strip(KEY_SEPARATOR)
            if not container_name:
                logger.warning(
                    "%s file(s) matched by glob '%s' sit at the root of bucket '%s' and are skipped: "
                    "a glob container needs a folder to be named after.",
                    len(files),
                    pattern,
                    bucket_name,
                )
                continue
            file_keys = [k for k, _ in files]

            partition_columns, is_partitioned = _resolve_partitioning(entry, table_root, file_keys)

            structure_format = entry.structureFormat or infer_structure_format(file_keys[0])
            if not structure_format:
                logger.warning(
                    f"Could not determine file format for '{container_name}' "
                    f"(glob '{pattern}'). Set structureFormat on the manifest "
                    f"entry or use a recognized file extension. Skipping."
                )
                continue

            yield MetadataEntry(
                dataPath=container_name,
                structureFormat=structure_format,
                separator=entry.separator,
                isPartitioned=is_partitioned,
                partitionColumns=partition_columns,
                depth=0,
                unstructuredFormats=None,
                unstructuredData=False,
            )

    def expand_entries(self, bucket_name: str, entries: list[MetadataEntry]) -> list[MetadataEntry]:
        """Expand all entries whose dataPath is a glob. Literal paths pass
        through. Returns a concrete list safe to iterate multiple times.

        Each entry is expanded inside its own try/except so a failure on
        one (e.g. S3 AccessDenied mid-listing, a malformed glob, an
        unexpected parse error) does NOT block the other entries from
        processing. Failures are logged and reported to the workflow
        status so the user can see which entry went bad.
        """
        result: list[MetadataEntry] = []
        for entry in entries:
            try:
                result.extend(self.expand_entry(bucket_name, entry))
            except Exception as exc:
                self._listing_incomplete = True
                msg = (
                    f"Failed to expand manifest entry with dataPath "
                    f"'{entry.dataPath}' in bucket '{bucket_name}': "
                    f"{type(exc).__name__}: {exc}. "
                    f"Other entries will still be processed."
                )
                logger.warning(msg)
                if hasattr(self, "status") and hasattr(self.status, "warning"):
                    self.status.warning(bucket_name, msg)
        return result

    def filter_manifest_entries(self, bucket_name: str, entries: list[MetadataEntry]) -> list[MetadataEntry]:
        """Drop manifest entries whose ``dataPath`` should not become a
        container, applying:

        1. Default Spark/Delta artifact skip list (``_SUCCESS``,
           ``_delta_log``, ``_temporary``, ``_spark_metadata``, ``.tmp``)
           so these never leak into the catalog even when a manifest
           accidentally lists them.
        2. The pipeline's ``containerFilterPattern`` (includes / excludes
           / regex) against the **dataPath**. This lets users write a
           single pipeline-level rule (e.g. ``excludes: ["_SUCCESS"]``)
           and have it apply across every bucket manifest without
           editing each manifest file.

        Called by the source after ``expand_entries`` so both literal
        and expanded entries are filtered uniformly.
        """
        from metadata.utils.filters import filter_by_container
        from metadata.utils.storage_utils import is_excluded_artifact

        pattern = getattr(self.source_config, "containerFilterPattern", None)
        filtered: list[MetadataEntry] = []
        for entry in entries:
            path = entry.dataPath or ""
            # 1. Default skip list — never let Spark artifacts become
            #    containers. Uses the full is_excluded_artifact check
            #    (segment-based + leaf-name sentinels like _SUCCESS.crc,
            #    _committed_*, *.crc) so glob-expanded unstructured
            #    entries pointing at sidecar files are caught too.
            if is_excluded_artifact(path):
                logger.info(
                    f"Skipping manifest entry '{path}' in bucket "
                    f"'{bucket_name}' — matches a default excluded "
                    f"path segment (Spark/Delta internal)."
                )
                if hasattr(self, "status") and hasattr(self.status, "filter"):
                    self.status.filter(path, "Default exclude (Spark artifact)")
                continue

            # 2. Pipeline-level containerFilterPattern against the dataPath.
            if pattern and filter_by_container(pattern, path):
                logger.info(
                    f"Skipping manifest entry '{path}' in bucket '{bucket_name}' — filtered by containerFilterPattern."
                )
                if hasattr(self, "status") and hasattr(self.status, "filter"):
                    self.status.filter(path, "containerFilterPattern excluded")
                continue

            filtered.append(entry)
        return filtered
