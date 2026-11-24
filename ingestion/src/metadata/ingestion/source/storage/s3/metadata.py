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
"""S3 object store extraction metadata"""

import json
import secrets
import traceback
from copy import deepcopy
from datetime import datetime, timedelta
from enum import Enum
from typing import Dict, Iterable, List, Optional, Tuple  # noqa: UP035

from pydantic import ValidationError

from metadata.generated.schema.api.data.createContainer import CreateContainerRequest
from metadata.generated.schema.entity.data import container
from metadata.generated.schema.entity.data.container import (
    Container,
    ContainerDataModel,
)
from metadata.generated.schema.entity.services.connections.database.datalake.s3Config import (
    S3Config,
)
from metadata.generated.schema.entity.services.connections.storage.s3Connection import (
    S3Connection,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.storage.containerMetadataConfig import (
    MetadataEntry,
    StorageContainerConfig,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import EntityName, FullyQualifiedEntityName
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.tagLabel import TagLabel
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.models.custom_pydantic import format_validation_error
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.storage.s3.models import (
    S3BucketResponse,
    S3ContainerDetails,
    S3Tag,
    S3TagResponse,
)
from metadata.ingestion.source.storage.storage_service import (
    KEY_SEPARATOR,
    OPENMETADATA_TEMPLATE_FILE_NAME,
    StorageServiceSource,
)
from metadata.readers.archive import (
    ArchiveEntry,
    S3BlobAdapter,
    is_archive_format,
    iter_archive_entries_with_schema,
    open_archive_reader,
)
from metadata.readers.dataframe.reader_factory import SupportedTypes
from metadata.readers.file.base import ReadException
from metadata.readers.file.config_source_factory import get_reader
from metadata.utils import fqn
from metadata.utils.filters import filter_by_container
from metadata.utils.logger import ingestion_logger
from metadata.utils.s3_utils import list_s3_objects
from metadata.utils.storage_utils import COLD_STORAGE_CLASSES, is_excluded_artifact
from metadata.utils.tag_utils import get_ometa_tag_and_classification, get_tag_label

logger = ingestion_logger()

S3_CLIENT_ROOT_RESPONSE = "Contents"

WILD_CARD = "*"


class S3Metric(Enum):
    NUMBER_OF_OBJECTS = "NumberOfObjects"
    BUCKET_SIZE_BYTES = "BucketSizeBytes"


class S3Source(StorageServiceSource):
    """
    Source implementation to ingest S3 buckets data.
    """

    def __init__(self, config: WorkflowSource, metadata: OpenMetadata):
        super().__init__(config, metadata)
        self.s3_client = self.connection.s3_client
        self.cloudwatch_client = self.connection.cloudwatch_client
        self.session = getattr(self.connection, "session", None)

        self._bucket_cache: Dict[str, Container] = {}  # noqa: UP006
        self._unstructured_container_cache: Dict[str, Tuple[str, str]] = {}  # noqa: UP006
        self.s3_reader = get_reader(config_source=S3Config(), client=self.s3_client)
        # Set to True when an S3 listing failed mid-run. While set, the
        # container source state is incomplete (containers we could not list
        # are absent from it), so ``mark_containers_as_deleted`` must be
        # skipped — otherwise live containers would be marked deleted.
        self._listing_incomplete: bool = False

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: Optional[str] = None):  # noqa: UP045
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: S3Connection = config.serviceConnection.root.config
        if not isinstance(connection, S3Connection):
            raise InvalidSourceException(f"Expected S3Connection, but got {connection}")
        return cls(config, metadata)

    def get_containers(self) -> Iterable[S3ContainerDetails]:
        bucket_results = self.fetch_buckets()

        for bucket_response in bucket_results:
            bucket_name = bucket_response.name
            try:
                # We always generate the parent container (the bucket)
                yield self._generate_unstructured_container(bucket_response=bucket_response)
                container_fqn = fqn._build(  # pylint: disable=protected-access
                    *(
                        self.context.get().objectstore_service,
                        self.context.get().container,
                    )
                )
                container_entity = self.metadata.get_by_name(entity=Container, fqn=container_fqn)
                self._bucket_cache[bucket_name] = container_entity
                self._unstructured_container_cache[container_fqn] = (
                    container_entity.id.root,
                    KEY_SEPARATOR,
                )
                parent_entity: EntityReference = EntityReference(
                    id=self._bucket_cache[bucket_name].id.root, type="container"
                )
                manifest_entries = self._resolve_manifest_entries(bucket_name)
                if manifest_entries:
                    expanded_entries = self.expand_entries(bucket_name=bucket_name, entries=manifest_entries)
                    # Apply containerFilterPattern + default Spark-artifact
                    # excludes to the concrete paths *before* we attempt to
                    # list sample files / infer schema. Prevents Issue #24823
                    # where entries like ``_SUCCESS`` or user-excluded paths
                    # would still be processed.
                    filtered_entries = self.filter_manifest_entries(bucket_name=bucket_name, entries=expanded_entries)
                    yield from self._generate_structured_containers(
                        bucket_response=bucket_response,
                        entries=filtered_entries,
                        parent=parent_entity,
                    )
                    yield from self._generate_unstructured_containers(
                        bucket_response=bucket_response,
                        entries=filtered_entries,
                        parent=parent_entity,
                    )

                # clean up the cache after each bucket
                self._unstructured_container_cache.clear()

            except ValidationError as err:
                self.status.failed(
                    StackTraceError(
                        name=bucket_response.name,
                        error=f"Validation error while creating Container from bucket details - {err}",
                        stackTrace=traceback.format_exc(),
                    )
                )
            except Exception as err:
                self.status.failed(
                    StackTraceError(
                        name=bucket_response.name,
                        error=f"Wild error while creating Container from bucket details - {err}",
                        stackTrace=traceback.format_exc(),
                    )
                )

    def mark_containers_as_deleted(self) -> Iterable[Either[DeleteEntity]]:
        """Skip deletion when an S3 listing failed mid-run.

        ``container_source_state`` only carries containers we actually
        yielded; an interrupted listing leaves the live-but-unlisted
        containers out of it, so the base deletion step would mark them
        deleted. Abort deletion in that case and let the recorded
        ``status.failed`` entry surface the problem.
        """
        if self._listing_incomplete:
            logger.warning(
                "Skipping container deletion because an S3 listing failed; the container source state is incomplete."
            )
            return
        yield from super().mark_containers_as_deleted()

    def _get_bucket_name_and_key(self, full_path: str | None) -> tuple[str, str]:
        """
        Method to get the bucket name and key from the full path
        """
        if full_path:
            parts = full_path.removeprefix("s3://").split(KEY_SEPARATOR)
            if len(parts) >= 2:
                return parts[0], KEY_SEPARATOR.join(parts[1:])
        return None, None

    def _get_root_bucket_name(self, full_path: str | None) -> str | None:
        """Return the bucket name when full_path points at a bucket root (no key)."""
        bucket_name = None
        if full_path:
            parts = full_path.removeprefix("s3://").split(KEY_SEPARATOR)
            if len(parts) == 1 and parts[0]:
                bucket_name = parts[0]
        return bucket_name

    def get_tag_by_fqn(self, entity_fqn: str) -> Optional[List[TagLabel]]:  # noqa: UP006, UP045
        """
        Pick up the tags registered in the context
        searching by entity FQN
        """
        try:
            tag_labels = []
            for tag_and_category in self.context.get().tags or []:
                if tag_and_category.fqn and tag_and_category.fqn.root == entity_fqn:
                    tag_label = get_tag_label(
                        metadata=self.metadata,
                        tag_name=tag_and_category.tag_request.name.root,
                        classification_name=tag_and_category.classification_request.name.root,
                    )
                    if tag_label:
                        tag_labels.append(tag_label)
            return tag_labels or None  # noqa: TRY300
        except Exception as exc:
            logger.debug(f"Failed to ingest tags due to: {exc}")
            logger.debug(traceback.format_exc())

        return None

    def yield_container_tags(
        self, container_details: S3ContainerDetails
    ) -> Iterable[Either[OMetaTagAndClassification]]:
        """
        From topology. To be run for each container
        """
        try:
            if container_details.container_fqn:
                tags_list = self._fetch_s3_tags(container_details)
                for tag in tags_list:
                    yield from get_ometa_tag_and_classification(
                        tag_fqn=FullyQualifiedEntityName(container_details.container_fqn),
                        tags=[tag.Value],
                        classification_name=tag.Key,
                        tag_description="S3 TAG VALUE",
                        classification_description="S3 TAG KEY",
                    )
        except Exception as exc:
            logger.debug(f"Failed to ingest tags due to: {exc}")
            logger.debug(traceback.format_exc())

    def _fetch_s3_tags(self, container_details: S3ContainerDetails) -> list[S3Tag]:
        """Object tags for leaf files, bucket tags for the bucket container."""
        tags_list: list[S3Tag] = []
        bucket_name, key = self._get_bucket_name_and_key(container_details.fullPath)
        if container_details.leaf_container and bucket_name and key:
            response = self.s3_client.get_object_tagging(Bucket=bucket_name, Key=key)
            tags_list = S3TagResponse.model_validate(response).TagSet
        else:
            root_bucket = self._get_root_bucket_name(container_details.fullPath)
            if root_bucket:
                response = self.s3_client.get_bucket_tagging(Bucket=root_bucket)
                tags_list = S3TagResponse.model_validate(response).TagSet
        return tags_list

    def yield_create_container_requests(
        self, container_details: S3ContainerDetails
    ) -> Iterable[Either[CreateContainerRequest]]:
        container_request = CreateContainerRequest(
            name=EntityName(container_details.name),
            prefix=container_details.prefix,
            numberOfObjects=container_details.number_of_objects,
            size=container_details.size,
            dataModel=container_details.data_model,
            service=FullyQualifiedEntityName(self.context.get().objectstore_service),
            parent=container_details.parent,
            sourceUrl=container_details.sourceUrl,
            fileFormats=container_details.file_formats,
            fullPath=container_details.fullPath,
            tags=self.get_tag_by_fqn(container_details.container_fqn),
        )
        yield Either(right=container_request)
        self.register_record(container_request=container_request)

    def get_size(self, bucket_name: str, file_path: str) -> Optional[float]:  # noqa: UP045
        """
        Method to get the size of the file
        """
        try:
            file_obj = self.s3_client.head_object(Bucket=bucket_name, Key=file_path)
            return file_obj["ContentLength"]
        except Exception as exc:
            logger.debug(f"Failed to get size of file due to {exc}")
            logger.debug(traceback.format_exc())
        return None

    def _generate_inner_file_container(
        self,
        entry: ArchiveEntry,
        archive_ref: EntityReference,
        archive_prefix: str,
        columns: list,
        entry_format: SupportedTypes | None,
        bucket_name: str,
    ) -> Iterable[S3ContainerDetails]:
        """Yield one child container for an inner archive entry."""
        inner_name = entry.name.split("/")[-1]
        inner_prefix = f"{archive_prefix}/{entry.name.lstrip(KEY_SEPARATOR)}"
        try:
            file_formats = [container.FileFormat(entry_format.value)] if entry_format else []
        except ValueError:
            file_formats = []
        data_model = ContainerDataModel(isPartitioned=False, columns=columns) if columns else None
        yield S3ContainerDetails(  # pyright: ignore[reportCallIssue]
            name=inner_name,
            prefix=inner_prefix,
            size=entry.size,
            file_formats=file_formats,
            data_model=data_model,
            parent=archive_ref,
            leaf_container=True,
            fullPath=self._get_full_path(bucket_name, inner_prefix),
            sourceUrl=self._get_object_source_url(
                bucket_name=bucket_name,
                prefix=self._clean_path(inner_prefix),
            ),
        )

    def _generate_archive_containers(
        self,
        bucket_response: S3BucketResponse,
        metadata_entry: MetadataEntry,
        parent: EntityReference | None = None,
    ) -> Iterable[S3ContainerDetails]:
        """Yield a parent container for the archive blob, then child containers for each inner file.

        Schema is inferred once from the first valid inner file and reused for all children
        (Uniform Schema Requirement).
        """
        bucket_name = bucket_response.name
        archive_path = metadata_entry.dataPath.strip(KEY_SEPARATOR)
        archive_size = self.get_size(bucket_name, archive_path)
        prefix = f"{KEY_SEPARATOR}{archive_path}"

        yield S3ContainerDetails(  # pyright: ignore[reportCallIssue]
            name=archive_path,
            prefix=prefix,
            creation_date=(bucket_response.creation_date.isoformat() if bucket_response.creation_date else None),
            size=archive_size,
            file_formats=[],
            data_model=None,
            parent=parent,
            fullPath=self._get_full_path(bucket_name, prefix),
            sourceUrl=self._get_object_source_url(
                bucket_name=bucket_name,
                prefix=archive_path,
            ),
        )

        archive_fqn = fqn._build(  # pylint: disable=protected-access
            getattr(self.context.get(), "objectstore_service"),  # noqa: B009
            bucket_name,
            archive_path,
        )
        archive_entity = self.metadata.get_by_name(entity=Container, fqn=archive_fqn)
        if archive_entity is None:
            logger.warning(f"Archive container {archive_fqn!r} not found after creation; skipping children")
            return
        archive_ref = EntityReference(id=archive_entity.id.root, type="container")  # pyright: ignore[reportCallIssue]

        blob = S3BlobAdapter(self.s3_client, bucket_name, archive_path)
        structure_format = metadata_entry.structureFormat or ""
        with open_archive_reader(blob, structure_format) as reader:
            for entry, columns, entry_format in iter_archive_entries_with_schema(reader):
                yield from self._generate_inner_file_container(
                    entry=entry,
                    archive_ref=archive_ref,
                    archive_prefix=prefix,
                    columns=columns,
                    entry_format=entry_format,
                    bucket_name=bucket_name,
                )

    def _generate_container_details(
        self,
        bucket_response: S3BucketResponse,
        metadata_entry: MetadataEntry,
        parent: Optional[EntityReference] = None,  # noqa: UP045
    ) -> Optional[S3ContainerDetails]:  # noqa: UP045
        bucket_name = bucket_response.name

        if not metadata_entry.structureFormat:
            return None

        sample_key = self._get_sample_file_path(bucket_name=bucket_name, metadata_entry=metadata_entry)
        # if we have a sample file to fetch a schema from
        if sample_key:
            try:
                columns = self._get_columns(
                    container_name=bucket_name,
                    sample_key=sample_key,
                    metadata_entry=metadata_entry,
                    config_source=S3Config(securityConfig=self.service_connection.awsConfig),
                    client=self.s3_client,
                    session=self.session,
                )
            except Exception as err:
                self.status.failed(
                    error=StackTraceError(
                        name=f"{bucket_name}/{sample_key}",
                        error=f"Error extracting columns from [{bucket_name}/{sample_key}] due to: [{err}]",
                        stackTrace=traceback.format_exc(),
                    )
                )
                return None
            if columns:
                prefix = f"{KEY_SEPARATOR}{metadata_entry.dataPath.strip(KEY_SEPARATOR)}"
                return S3ContainerDetails(
                    name=metadata_entry.dataPath.strip(KEY_SEPARATOR),
                    prefix=prefix,
                    creation_date=(
                        bucket_response.creation_date.isoformat() if bucket_response.creation_date else None
                    ),
                    file_formats=[container.FileFormat(metadata_entry.structureFormat)],
                    data_model=ContainerDataModel(isPartitioned=metadata_entry.isPartitioned, columns=columns),
                    parent=parent,
                    fullPath=self._get_full_path(bucket_name, prefix),
                    sourceUrl=self._get_object_source_url(
                        bucket_name=bucket_name,
                        prefix=metadata_entry.dataPath.strip(KEY_SEPARATOR),
                    ),
                )
        return None

    def _generate_structured_containers_by_depth(
        self,
        bucket_response: S3BucketResponse,
        metadata_entry: MetadataEntry,
        parent: Optional[EntityReference] = None,  # noqa: UP045
    ) -> Iterable[S3ContainerDetails]:
        try:
            prefix = self._get_sample_file_prefix(metadata_entry=metadata_entry)
            if prefix:
                kwargs = {"Bucket": bucket_response.name, "Prefix": prefix}
                response = list_s3_objects(self.s3_client, **kwargs)
                # total depth is depth of prefix + depth of the metadata entry
                total_depth = metadata_entry.depth + len(prefix[:-1].split("/"))
                candidate_keys = {
                    "/".join(entry.get("Key").split("/")[:total_depth]) + "/"
                    for entry in response
                    if entry
                    and entry.get("Key")
                    and len(entry.get("Key").split("/")) > total_depth
                    and not is_excluded_artifact(entry.get("Key"))
                }
                for key in candidate_keys:
                    metadata_entry_copy = deepcopy(metadata_entry)
                    metadata_entry_copy.dataPath = key.strip(KEY_SEPARATOR)
                    structured_container: Optional[S3ContainerDetails] = self._generate_container_details(  # noqa: UP045
                        bucket_response=bucket_response,
                        metadata_entry=metadata_entry_copy,
                        parent=parent,
                    )
                    if structured_container:
                        yield structured_container
        except Exception as err:
            # Surface the error on the workflow status (e.g. AccessDenied from
            # list_s3_objects) instead of silently logging it, so a partial or
            # empty listing is reported as a failure rather than success.
            # Mark the listing incomplete so container deletion is skipped:
            # the source state is missing every container we could not list,
            # and deleting against it would drop live containers.
            self._listing_incomplete = True
            self.status.failed(
                StackTraceError(
                    name=metadata_entry.dataPath,
                    error=f"Error while generating structured containers by depth for {metadata_entry.dataPath} - {err}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _generate_structured_containers(
        self,
        bucket_response: S3BucketResponse,
        entries: List[MetadataEntry],  # noqa: UP006
        parent: Optional[EntityReference] = None,  # noqa: UP045
    ) -> Iterable[S3ContainerDetails]:
        for metadata_entry in entries:
            logger.info(
                f"Extracting metadata from path {metadata_entry.dataPath.strip(KEY_SEPARATOR)} "
                f"and generating structured container"
            )
            if is_archive_format(metadata_entry.structureFormat):
                try:
                    yield from self._generate_archive_containers(
                        bucket_response=bucket_response,
                        metadata_entry=metadata_entry,
                        parent=parent,
                    )
                except (ValueError, OSError) as exc:
                    logger.warning(f"Failed processing archive {metadata_entry.dataPath!r}: {exc}")
                    logger.debug(traceback.format_exc())
                except Exception as exc:
                    logger.error(
                        f"Unexpected error processing archive {metadata_entry.dataPath!r}: {exc}", exc_info=True
                    )
                continue
            if metadata_entry.depth == 0:
                structured_container: Optional[S3ContainerDetails] = self._generate_container_details(  # noqa: UP045
                    bucket_response=bucket_response,
                    metadata_entry=metadata_entry,
                    parent=parent,
                )
                if structured_container:
                    yield structured_container
            else:
                yield from self._generate_structured_containers_by_depth(
                    bucket_response=bucket_response,
                    metadata_entry=metadata_entry,
                    parent=parent,
                )

    def is_valid_unstructured_file(self, accepted_extensions: List, key: str) -> bool:  # noqa: UP006
        # Split the string into a list of values
        if WILD_CARD in accepted_extensions:
            return True

        for ext in accepted_extensions:  # noqa: SIM110
            if key.endswith(ext):
                return True

        return False

    def _yield_parents_of_unstructured_container(
        self,
        bucket_name: str,
        list_of_parent: List[str],  # noqa: UP006
        parent: Optional[EntityReference] = None,  # noqa: UP045
    ):
        full_path = self._get_full_path(bucket_name)
        sub_parent = parent
        for i in range(len(list_of_parent) - 1):
            container_fqn = fqn._build(  # pylint: disable=protected-access
                *(
                    self.context.get().objectstore_service,
                    bucket_name,
                    *list_of_parent[: i + 1],
                )
            )
            if container_fqn in self._unstructured_container_cache:
                parent_id, full_path = self._unstructured_container_cache[container_fqn]
                sub_parent = EntityReference(id=parent_id, type="container")
                continue
            yield S3ContainerDetails(
                name=list_of_parent[i],
                prefix=full_path,
                file_formats=[],
                parent=sub_parent,
                fullPath=full_path + KEY_SEPARATOR + list_of_parent[i],
                sourceUrl=self._get_object_source_url(
                    bucket_name=bucket_name,
                    prefix=self._clean_path(full_path + KEY_SEPARATOR + list_of_parent[i]),
                ),
            )
            container_entity = self.metadata.get_by_name(entity=Container, fqn=container_fqn)
            full_path += KEY_SEPARATOR + list_of_parent[i]
            self._unstructured_container_cache[container_fqn] = (
                container_entity.id.root,
                full_path,
            )
            sub_parent = EntityReference(id=container_entity.id.root, type="container")

    def _yield_nested_unstructured_containers(
        self,
        bucket_response: S3BucketResponse,
        metadata_entry: MetadataEntry,
        parent: Optional[EntityReference] = None,  # noqa: UP045
    ):
        bucket_name = bucket_response.name
        kwargs = {"Bucket": bucket_name, "Prefix": metadata_entry.dataPath}
        response = list_s3_objects(self.s3_client, **kwargs)
        candidate_keys = [
            entry["Key"]
            for entry in response
            if entry
            and entry.get("Key")
            and not entry.get("Key").endswith("/")
            and "/_delta_log/" not in entry.get("Key")
            and not entry.get("Key").endswith("/_SUCCESS")
        ]
        for key in candidate_keys:
            if self.is_valid_unstructured_file(metadata_entry.unstructuredFormats, key):
                logger.info(
                    f"Extracting metadata from path {key.strip(KEY_SEPARATOR)} and generating unstructured container"
                )
                list_of_parent = key.strip(KEY_SEPARATOR).split(KEY_SEPARATOR)
                yield from self._yield_parents_of_unstructured_container(bucket_name, list_of_parent, parent)
                parent_fqn = fqn._build(  # pylint: disable=protected-access
                    *(
                        self.context.get().objectstore_service,
                        bucket_name,
                        *list_of_parent[:-1],
                    )
                )
                parent_id, parent_path = self._unstructured_container_cache[parent_fqn]
                container_fqn = fqn._build(  # pylint: disable=protected-access
                    *(
                        self.context.get().objectstore_service,
                        bucket_name,
                        *list_of_parent,
                    )
                )
                size = self.get_size(bucket_name, key)
                yield S3ContainerDetails(
                    name=list_of_parent[-1],
                    prefix=self._clean_path(parent_path + KEY_SEPARATOR),
                    file_formats=[],
                    size=size,
                    container_fqn=container_fqn,
                    leaf_container=True,
                    parent=EntityReference(id=parent_id, type="container"),
                    fullPath=self._get_full_path(bucket_name, key),
                    sourceUrl=self._get_object_source_url(
                        bucket_name=bucket_name,
                        prefix=self._clean_path(parent_path + KEY_SEPARATOR + list_of_parent[-1]),
                    ),
                )

    def _generate_unstructured_containers(
        self,
        bucket_response: S3BucketResponse,
        entries: List[MetadataEntry],  # noqa: UP006
        parent: Optional[EntityReference] = None,  # noqa: UP045
    ) -> Iterable[S3ContainerDetails]:
        bucket_name = bucket_response.name
        for metadata_entry in entries:
            if metadata_entry.structureFormat:
                continue
            if metadata_entry.unstructuredFormats:
                yield from self._yield_nested_unstructured_containers(
                    bucket_response=bucket_response,
                    metadata_entry=metadata_entry,
                    parent=parent,
                )
            else:
                logger.info(
                    f"Extracting metadata from path {metadata_entry.dataPath.strip(KEY_SEPARATOR)} "
                    f"and generating unstructured container"
                )
                prefix = f"{KEY_SEPARATOR}{metadata_entry.dataPath.strip(KEY_SEPARATOR)}"
                yield S3ContainerDetails(
                    name=metadata_entry.dataPath.strip(KEY_SEPARATOR),
                    prefix=prefix,
                    file_formats=[],
                    data_model=None,
                    parent=parent,
                    size=self.get_size(
                        bucket_name=bucket_name,
                        file_path=metadata_entry.dataPath.strip(KEY_SEPARATOR),
                    ),
                    fullPath=self._get_full_path(bucket_name, prefix),
                    sourceUrl=self._get_object_source_url(
                        bucket_name=bucket_name,
                        prefix=metadata_entry.dataPath.strip(KEY_SEPARATOR),
                    ),
                )

    def list_keys(self, bucket_name: str, prefix: str) -> Iterable[Tuple[str, int]]:  # noqa: UP006
        """List (key, size_bytes) for all files under prefix.

        Filters out directories, cold storage objects, and Spark/Delta
        sentinel artifacts (``_SUCCESS``, ``*.crc``, ``_committed_*``,
        etc.) so they never participate in glob matching or grouping.
        """
        for obj in list_s3_objects(self.s3_client, Bucket=bucket_name, Prefix=prefix):
            key = obj.get("Key", "")
            if not key or key.endswith("/"):
                continue
            storage_class = obj.get("StorageClass", "STANDARD")
            if storage_class in COLD_STORAGE_CLASSES:
                continue
            if is_excluded_artifact(key):
                continue
            yield key, obj.get("Size", 0)

    def fetch_buckets(self) -> List[S3BucketResponse]:  # noqa: UP006
        results: List[S3BucketResponse] = []  # noqa: UP006
        try:
            if self.service_connection.bucketNames:
                return [S3BucketResponse(Name=bucket_name) for bucket_name in self.service_connection.bucketNames]
            # No pagination required, as there is a hard 1000 limit on nr of buckets per aws account
            for bucket in self.s3_client.list_buckets().get("Buckets") or []:
                if filter_by_container(
                    self.source_config.containerFilterPattern,
                    container_name=bucket["Name"],
                ):
                    self.status.filter(bucket["Name"], "Bucket Filtered Out")
                else:
                    results.append(S3BucketResponse.model_validate(bucket))
        except Exception as err:
            logger.debug(traceback.format_exc())
            logger.error(f"Failed to fetch buckets list - {err}")
        return results

    def _fetch_metric(self, bucket_name: str, metric: S3Metric) -> float:
        try:
            raw_result = self.cloudwatch_client.get_metric_data(
                MetricDataQueries=[
                    {
                        "Id": "total_nr_of_object_request",
                        "MetricStat": {
                            "Metric": {
                                "Namespace": "AWS/S3",
                                "MetricName": metric.value,
                                "Dimensions": [
                                    {"Name": "BucketName", "Value": bucket_name},
                                    {
                                        "Name": "StorageType",
                                        # StandardStorage-only support for BucketSizeBytes for now
                                        "Value": (
                                            "StandardStorage"
                                            if metric == S3Metric.BUCKET_SIZE_BYTES
                                            else "AllStorageTypes"
                                        ),
                                    },
                                ],
                            },
                            "Period": 60,
                            "Stat": "Average",
                            "Unit": ("Bytes" if metric == S3Metric.BUCKET_SIZE_BYTES else "Count"),
                        },
                    },
                ],
                StartTime=datetime.now() - timedelta(days=2),
                # metrics generated daily, ensure there is at least 1 entry
                EndTime=datetime.now(),
                ScanBy="TimestampDescending",
            )
            if raw_result["MetricDataResults"]:
                first_metric = raw_result["MetricDataResults"][0]
                if first_metric["StatusCode"] == "Complete" and first_metric["Values"]:
                    return int(first_metric["Values"][0])
        except Exception:
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed fetching metric {metric.value} for bucket {bucket_name}, returning 0")
        return 0

    def _generate_unstructured_container(self, bucket_response: S3BucketResponse) -> S3ContainerDetails:
        return S3ContainerDetails(  # pyright: ignore[reportCallIssue]
            name=bucket_response.name,
            prefix=KEY_SEPARATOR,
            container_fqn=fqn._build(  # pylint: disable=protected-access
                getattr(self.context.get(), "objectstore_service"),  # noqa: B009
                bucket_response.name,
            ),
            creation_date=(bucket_response.creation_date.isoformat() if bucket_response.creation_date else None),
            number_of_objects=self._fetch_metric(bucket_name=bucket_response.name, metric=S3Metric.NUMBER_OF_OBJECTS),
            size=self._fetch_metric(bucket_name=bucket_response.name, metric=S3Metric.BUCKET_SIZE_BYTES),
            file_formats=[],
            data_model=None,
            fullPath=self._get_full_path(bucket_name=bucket_response.name),
            sourceUrl=self._get_bucket_source_url(bucket_name=bucket_response.name),
        )

    def _clean_path(self, path: str) -> str:
        return path.strip(KEY_SEPARATOR)

    def _get_full_path(self, bucket_name: str, prefix: str = None) -> Optional[str]:  # noqa: RUF013, UP045
        """
        Method to get the full path of the file
        """
        if bucket_name is None:
            return None

        full_path = f"s3://{self._clean_path(bucket_name)}"

        if prefix:
            full_path += f"/{self._clean_path(prefix)}"

        return full_path

    def _get_sample_file_path(self, bucket_name: str, metadata_entry: MetadataEntry) -> Optional[str]:  # noqa: UP045
        """
        Given a bucket and a metadata entry, returns the full path key to a
        file which can then be used to infer schema, or None if no suitable
        file exists.

        Spark/Delta artifacts (``_SUCCESS``, ``_SUCCESS.crc``,
        ``_delta_log``, ``_temporary``, ``_spark_metadata``, ``.tmp``,
        ``_committed_*``, ``_started_*``) are always skipped — these
        sentinel files are commonly 0-byte or non-parquet and would
        crash the schema-inference readers (see Issue #24823).

        The entry's ``structureFormat`` (if set) is used to prefer a
        matching extension so a ``.parquet`` table is not sampled from
        a neighbouring ``.csv`` or ``.crc`` file.
        """
        prefix = self._get_sample_file_prefix(metadata_entry=metadata_entry)
        if not prefix:
            return None

        # this will look only in the first 1000 files under that path
        # (default for list_objects_v2). Pagination would incur unwanted costs.
        try:
            response = self.s3_client.list_objects_v2(Bucket=bucket_name, Prefix=prefix)
            all_keys = [
                entry["Key"]
                for entry in response.get(S3_CLIENT_ROOT_RESPONSE, []) or []
                if entry
                and entry.get("Key")
                and not entry.get("Key").endswith("/")
                and not is_excluded_artifact(entry.get("Key"))
            ]
            # Prefer files that match the requested structureFormat
            # extension when one is set; fall back to any remaining file
            # if none match (some tables write parquet with uncommon
            # extensions like .pq / .parq).
            fmt = (metadata_entry.structureFormat or "").strip().lower()
            if fmt:
                preferred = [k for k in all_keys if k.lower().endswith("." + fmt)]
                candidate_keys = preferred or all_keys
            else:
                candidate_keys = all_keys

            if candidate_keys:
                result_key = secrets.choice(candidate_keys)
                logger.info(f"File {result_key} was picked to infer data structure from.")
                return result_key
            logger.warning(f"No sample files found in {prefix} with {metadata_entry.structureFormat} extension")
            return None  # noqa: TRY300
        except Exception:
            logger.debug(traceback.format_exc())
            logger.warning(f"Error when trying to list objects in S3 bucket {bucket_name} at prefix {prefix}")
            return None

    def get_aws_bucket_region(self, bucket_name: str) -> str:
        """
        Method to fetch the bucket region
        """
        region = None
        try:
            region_resp = self.s3_client.get_bucket_location(Bucket=bucket_name)
            region = region_resp.get("LocationConstraint")
        except Exception:
            logger.debug(traceback.format_exc())
            logger.error(f"Unable to get the region for bucket: {bucket_name}")
        return region or self.service_connection.awsConfig.awsRegion

    def _get_bucket_source_url(self, bucket_name: str) -> Optional[str]:  # noqa: UP045
        """
        Method to get the source url of s3 bucket
        """
        try:
            # Check if custom console endpoint URL is configured (for external S3-compatible storage)
            console_endpoint_url = getattr(self.service_connection, "consoleEndpointURL", None)

            # If no custom console endpoint, use AWS S3 console with region
            if not console_endpoint_url:
                region = self.get_aws_bucket_region(bucket_name=bucket_name)
                return f"https://s3.console.aws.amazon.com/s3/buckets/{bucket_name}?region={region}&tab=objects"

            # For external S3-compatible storage, user provides the full base path
            # (e.g., http://localhost:9001/browser/ for MinIO)
            # We just append the bucket name
            base_url = str(console_endpoint_url).rstrip("/")
            return f"{base_url}/{bucket_name}/"  # noqa: TRY300

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Unable to get source url: {exc}")
        return None

    def _get_object_source_url(self, bucket_name: str, prefix: str) -> Optional[str]:  # noqa: UP045
        """
        Method to get the source url of s3 bucket
        """
        try:
            # Check if custom console endpoint URL is configured (for external S3-compatible storage)
            console_endpoint_url = getattr(self.service_connection, "consoleEndpointURL", None)

            # If no custom console endpoint, use AWS S3 console with region
            if not console_endpoint_url:
                region = self.get_aws_bucket_region(bucket_name=bucket_name)
                return (
                    f"https://s3.console.aws.amazon.com/s3/buckets/{bucket_name}"
                    f"?region={region}&prefix={prefix}/"
                    f"&showversions=false"
                )

            # For external S3-compatible storage, user provides the full base path
            # (e.g., http://localhost:9001/browser/ for MinIO)
            # We just append the bucket name and prefix
            base_url = str(console_endpoint_url).rstrip("/")
            return f"{base_url}/{bucket_name}/{prefix}/"  # noqa: TRY300

        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.error(f"Unable to get source url: {exc}")
        return None

    def _load_metadata_file(self, bucket_name: str) -> Optional[StorageContainerConfig]:  # noqa: UP045
        """
        Load the metadata template file from the root of the bucket, if it exists.

        Errors are distinguished so users can diagnose why a bucket was not
        registered:

        - Missing file → logged at INFO (expected when no manifest is used)
        - JSON syntax error → WARNING with line/column
        - Schema validation error (e.g. missing required field, wrong type) →
          WARNING with Pydantic's per-field message
        - Any other error → WARNING with the exception repr

        All non-missing errors are also recorded on the workflow ``status``
        so they show up in the Ingestion tab alongside other warnings.
        """
        manifest_uri = f"s3://{bucket_name}/{OPENMETADATA_TEMPLATE_FILE_NAME}"
        try:
            logger.info(f"Looking for metadata template file at - {manifest_uri}")
            response_object = self.s3_reader.read(
                path=OPENMETADATA_TEMPLATE_FILE_NAME,
                bucket_name=bucket_name,
                verbose=False,
            )
        except ReadException:
            logger.info(
                f"No manifest file found at {manifest_uri} — falling back to "
                f"defaultManifest / global manifest if configured."
            )
            return None

        try:
            content = json.loads(response_object)
        except json.JSONDecodeError as exc:
            msg = (
                f"Bucket manifest {manifest_uri} is not valid JSON "
                f"(line {exc.lineno}, column {exc.colno}): {exc.msg}. "
                f"This bucket will use the defaultManifest fallback if one is "
                f"configured; otherwise no nested containers will be ingested."
            )
            logger.warning(msg)
            self.status.warning(bucket_name, msg)
            return None

        try:
            metadata_config = StorageContainerConfig.model_validate(content)
        except ValidationError as exc:
            msg = (
                f"Bucket manifest {manifest_uri} does not match the expected "
                f"schema: {format_validation_error(exc)}. This bucket will use the defaultManifest "
                f"fallback if one is configured; otherwise no nested "
                f"containers will be ingested."
            )
            logger.warning(msg)
            self.status.warning(bucket_name, msg)
            return None
        except Exception as exc:  # pragma: no cover — defensive
            logger.debug(traceback.format_exc())
            msg = f"Unexpected error loading manifest {manifest_uri}: {exc}"
            logger.warning(msg)
            self.status.warning(bucket_name, msg)
            return None

        logger.info(f"Loaded bucket-level manifest from {manifest_uri}")
        return metadata_config
