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
# pylint: disable=too-many-lines
"""
Airflow source to extract metadata from OM UI
"""

import json
import traceback
import zlib
from collections import Counter, defaultdict
from collections.abc import Iterable
from datetime import datetime
from enum import Enum
from typing import Any, cast
from urllib.parse import quote

from pydantic import BaseModel, ValidationError
from sqlalchemy import SQLColumnExpression, and_, column, func, inspect, literal
from sqlalchemy.orm import Session

from airflow.models import BaseOperator, DagRun, TaskInstance
from airflow.models.dag import DagModel
from airflow.models.serialized_dag import SerializedDagModel
from airflow.serialization.definitions.dag import SerializedDAG
from metadata.domain.tags import TagDefinition
from metadata.generated.schema.api.data.createPipeline import CreatePipelineRequest
from metadata.generated.schema.api.lineage.addLineage import AddLineageRequest
from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.data.pipeline import (
    Pipeline,
    PipelineState,
    PipelineStatus,
    StatusType,
    Task,
    TaskStatus,
)
from metadata.generated.schema.entity.data.table import Table
from metadata.generated.schema.entity.services.connections.pipeline.airflowConnection import (
    AirflowConnection,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import (
    EntityName,
    FullyQualifiedEntityName,
    Markdown,
    SourceUrl,
    Timestamp,
)
from metadata.generated.schema.type.entityLineage import EntitiesEdge, LineageDetails
from metadata.generated.schema.type.entityLineage import Source as LineageSource
from metadata.generated.schema.type.entityReference import EntityReference
from metadata.generated.schema.type.entityReferenceList import EntityReferenceList
from metadata.generated.schema.type.pipelineObservability import PipelineObservability
from metadata.generated.schema.type.tagLabel import (
    LabelType,
    State,
    TagFQN,
    TagLabel,
    TagSource,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.connections.session import create_and_bind_session
from metadata.ingestion.models.delete_entity import DeleteEntity
from metadata.ingestion.models.ometa_classification import OMetaTagAndClassification
from metadata.ingestion.models.patch_request import PatchRequest
from metadata.ingestion.models.pipeline_status import OMetaPipelineStatus
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.pipeline.airflow.lineage_parser import (
    XLets,
    get_xlets_from_dag,
)
from metadata.ingestion.source.pipeline.airflow.models import (
    AirflowDag,
    AirflowDagDetails,
    AirflowTask,
)
from metadata.ingestion.source.pipeline.airflow.utils import (
    get_schedule_interval,
    run_start_time,
    run_time,
)
from metadata.ingestion.source.pipeline.pipeline_service import PipelineServiceSource
from metadata.utils import fqn
from metadata.utils.constants import ENTITY_REFERENCE_TYPE_MAP
from metadata.utils.helpers import clean_uri, datetime_to_ts
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

AIRFLOW_TAG_CATEGORY = "AirflowTags"
# A DAG tag `Tier.<name>`, such as `Tier.Tier1`, sets the pipeline's Tier instead
TIER_CLASSIFICATION = "Tier"


class AirflowTaskStatus(Enum):
    SUCCESS = "success"
    FAILED = "failed"
    QUEUED = "queued"
    REMOVED = "removed"
    SKIPPED = "skipped"
    RUNNING = "running"
    UPSTREAM_FAILED = "upstream_failed"


STATUS_MAP = {
    AirflowTaskStatus.SUCCESS.value: StatusType.Successful.value,
    AirflowTaskStatus.FAILED.value: StatusType.Failed.value,
    AirflowTaskStatus.QUEUED.value: StatusType.Pending.value,
    AirflowTaskStatus.SKIPPED.value: StatusType.Skipped.value,
    AirflowTaskStatus.RUNNING.value: StatusType.Pending.value,
    AirflowTaskStatus.UPSTREAM_FAILED.value: StatusType.Failed.value,
}

# Upper bound on run_ids sent in a single TaskInstance bulk query. Keeps peak
# memory bounded and stays well below common DB driver IN(...) parameter caps
# (SQLite 999, some MySQL configs 1000). yield_pipeline_status chunks the
# eligible DagRuns by this size and yields statuses per chunk, so a failure in
# one chunk does not wipe out the whole DAG's status ingestion.
_TASK_INSTANCE_RUN_ID_CHUNK_SIZE = 50


class OMTaskInstance(BaseModel):
    """
    Custom model we get from the Airflow db
    as a scoped SELECT from TaskInstance
    """

    task_id: str
    state: str | None
    start_date: datetime | None
    end_date: datetime | None


# pylint: disable=too-many-locals,too-many-nested-blocks,too-many-boolean-expressions
class AirflowSource(PipelineServiceSource):
    """
    Implements the necessary methods ot extract
    Pipeline metadata from Airflow's metadata db
    """

    _status_cache_dag_id: str | None = None

    def __init__(
        self,
        config: WorkflowSource,
        metadata: OpenMetadata,
    ):
        super().__init__(config, metadata)
        self.today = datetime.now().strftime("%Y-%m-%d")
        self._session = None

        # Status and lineage stages request the same DAG's runs back-to-back;
        # cache the last DAG so we query once per DAG instead of twice.
        self._status_cache_dag_id = None
        self._status_cache_runs: list[DagRun] = []

        self._execution_date_column = None
        self._is_remote_airflow_3 = None
        self._dag_listing_complete = True
        self._tier_labels: dict[str, TagLabel | None] = {}

    @property
    def is_remote_airflow_3(self):
        """
        Dynamically check if the remote Airflow instance is version 3.x
        by inspecting the database schema.
        """
        if self._is_remote_airflow_3 is not None:
            return self._is_remote_airflow_3

        try:
            inspector = inspect(self.session.get_bind())
            tables = inspector.get_table_names()

            # Airflow 3.x removed the 'task_instance' primary key column 'map_index'
            # and uses 'run_id' instead of 'execution_date' more consistently
            # Check for the presence of specific Airflow 3.x schema characteristics
            if "dag_run" in tables:
                columns = {col["name"] for col in inspector.get_columns("dag_run")}
                # logical_date exists in both late 2.x and 3.x, but
                # the absence of 'execution_date' is a strong indicator of 3.x
                if "logical_date" in columns and "execution_date" not in columns:
                    self._is_remote_airflow_3 = True
                else:
                    self._is_remote_airflow_3 = False
            else:
                # Fallback to False (assume Airflow 2.x) if we can't determine
                self._is_remote_airflow_3 = False
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed to detect remote Airflow version - {exc}. Assuming Airflow 2.x")
            self._is_remote_airflow_3 = False

        logger.info(f"Detected remote Airflow version: {'3.x' if self._is_remote_airflow_3 else '2.x'}")
        return self._is_remote_airflow_3

    @property
    def execution_date_column(self):
        """
        Dynamically check which column to use for execution date.
        """
        if self._execution_date_column:
            return self._execution_date_column

        try:
            inspector = inspect(self.session.get_bind())
            columns = [col["name"] for col in inspector.get_columns("dag_run")]
            if "logical_date" in columns:
                self._execution_date_column = "logical_date"
            else:
                self._execution_date_column = "execution_date"
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(f"Failed to inspect dag_run table columns - {exc}. Fallback to execution_date")
            self._execution_date_column = "execution_date"

        return self._execution_date_column

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        from metadata.generated.schema.entity.utils.airflowRestApiConnection import (
            AirflowRestApiConnection,
        )

        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: AirflowConnection = config.serviceConnection.root.config
        if not isinstance(connection, AirflowConnection):
            raise InvalidSourceException(f"Expected AirflowConnection, but got {connection}")
        if isinstance(connection.connection, AirflowRestApiConnection):
            from metadata.ingestion.source.pipeline.airflow.api.source import (
                AirflowApiSource,
            )

            return AirflowApiSource(config, metadata)
        return cls(config, metadata)

    @property
    def session(self) -> Session:
        """
        Return the SQLAlchemy session from the engine
        """
        if not self._session:
            self._session = create_and_bind_session(self.connection)

        return self._session

    @staticmethod
    def _extract_serialized_task(task: dict) -> dict:
        """
        Given the serialization changes introduced in Airflow 2.10,
        ensure compatibility with all versions.
        """
        if task.keys() == {"__var", "__type"}:
            return task["__var"]
        return task

    def yield_tag(self, pipeline_details: AirflowDagDetails) -> Iterable[Either[OMetaTagAndClassification]]:
        dag = pipeline_details.data.dag
        if dag is None:
            return
        for tag_name in dag.tags or []:
            if self._tier_label(tag_name):
                continue
            yield from self.register_tag(
                entity_fqn=self.get_pipeline_fqn(pipeline_details),
                definition=TagDefinition(
                    classification_name=AIRFLOW_TAG_CATEGORY,
                    tag_name=tag_name,
                    tag_description="Airflow Tag",
                    classification_description="Tags associated with airflow entities.",
                ),
            )

    def _tier_label(self, tag_name: str) -> TagLabel | None:
        """
        The Tier a DAG tag names, such as `Tier.Tier1`. None when the tag is not a Tier tag, or
        names a Tier that does not exist: such a tag stays an Airflow tag.
        """
        classification, _, tier = tag_name.partition(fqn.FQN_SEPARATOR)
        if classification.lower() != TIER_CLASSIFICATION.lower() or not tier:
            return None
        tier_fqn = f"{TIER_CLASSIFICATION}{fqn.FQN_SEPARATOR}{tier}"
        if tier_fqn not in self._tier_labels:
            try:
                exists = self.metadata.get_by_name(entity=Tag, fqn=tier_fqn) is not None
            except Exception as exc:
                # Not cached: a later DAG retries. This DAG keeps the tag as an Airflow tag
                logger.warning(f"Could not look up Tier [{tier_fqn}] for DAG tag [{tag_name}]: {exc}")
                return None
            if not exists:
                logger.warning(f"DAG tag [{tag_name}] names no existing Tier; it is ingested as an Airflow tag")
            self._tier_labels[tier_fqn] = (
                TagLabel(
                    tagFQN=TagFQN(tier_fqn),
                    labelType=LabelType.Automated,
                    state=State.Confirmed,
                    source=TagSource.Classification,
                )
                if exists
                else None
            )
        return self._tier_labels[tier_fqn]

    def _dag_tier(self, pipeline_details: AirflowDagDetails) -> TagLabel | None:
        """The one Tier the DAG's tags declare. A DAG that declares several sets none"""
        dag = pipeline_details.data.dag
        tiers = {
            label.tagFQN.root: label for label in map(self._tier_label, (dag.tags if dag else None) or []) if label
        }
        if len(tiers) > 1:
            logger.warning(f"DAG [{pipeline_details.dag_id}] declares several Tiers {sorted(tiers)}; none is set")
        return next(iter(tiers.values())) if len(tiers) == 1 else None

    def yield_pipeline_tier(self, pipeline_details: AirflowDagDetails) -> Iterable[Either[PatchRequest]]:
        """
        Set the pipeline's Tier from a `Tier.<name>` DAG tag. The DAG wins over a Tier already on
        the pipeline, as dbt's tier does over a table's. Removing the tag from the DAG leaves the
        Tier in place
        (ADR:2026-12-21-an-airflow-dag-tier-tag-sets-the-pipeline-tier).
        """
        try:
            tier = self._dag_tier(pipeline_details) if self.source_config.includeTags else None
            pipeline = (
                # tasks too: the patch sorts them, so a pipeline read without them would have its
                # tasks replaced with an empty list
                self.metadata.get_by_name(
                    entity=Pipeline, fqn=self.get_pipeline_fqn(pipeline_details), fields=["tags", "tasks"]
                )
                if tier
                else None
            )
            tags = (pipeline.tags if pipeline else None) or []
            stored = {tag.tagFQN.root for tag in tags if self._is_tier(tag)}
            if tier and pipeline and stored != {tier.tagFQN.root}:
                yield Either(
                    left=None,
                    right=PatchRequest(
                        original_entity=pipeline,
                        new_entity=pipeline.model_copy(
                            update={"tags": [tag for tag in tags if not self._is_tier(tag)] + [tier]}
                        ),
                        override_metadata=True,
                    ),
                )
        except Exception as exc:
            yield Either(
                right=None,
                left=StackTraceError(
                    name=f"{pipeline_details.dag_id} Tier",
                    error=f"Error setting the Tier of DAG [{pipeline_details.dag_id}]: {exc}",
                    stackTrace=traceback.format_exc(),
                ),
            )

    @staticmethod
    def _is_tier(tag: TagLabel) -> bool:
        return tag.tagFQN.root.startswith(f"{TIER_CLASSIFICATION}{fqn.FQN_SEPARATOR}")

    def get_pipeline_status(self, dag_id: str) -> list[DagRun]:
        """
        Return the DagRuns of given dag
        """
        if self._status_cache_dag_id == dag_id:
            return self._status_cache_runs
        try:
            # The Airflow SDK is always v3.x (which has logical_date on the ORM model),
            # but we may connect to Airflow 2.x databases (which have execution_date column).
            # Use column() to reference the actual database column name regardless of ORM.
            db_date_column = column(self.execution_date_column)

            dag_run_list = (
                self.session.query(
                    DagRun.dag_id,
                    DagRun.run_id,
                    DagRun.queued_at,
                    db_date_column.label("date_value"),
                    DagRun.start_date,
                    DagRun.end_date,
                    DagRun.state,
                )
                .filter(DagRun.dag_id == dag_id)
                .order_by(func.coalesce(db_date_column, DagRun.start_date).desc())
                .limit(self.config.serviceConnection.root.config.numberOfStatus)  # pyright: ignore[reportAttributeAccessIssue]
                .all()
            )

            dag_run_dict = [elem._asdict() for elem in dag_run_list]

            # Build DagRun manually to not fall into new/old columns from
            # different Airflow versions
            dag_runs = []
            for elem in dag_run_dict:
                date_value = elem.get("date_value")

                # Build kwargs - always use logical_date since SDK is Airflow 3.x
                kwargs = {
                    "dag_id": elem.get("dag_id"),
                    "run_id": elem.get("run_id"),
                    "queued_at": elem.get("queued_at"),
                    "start_date": elem.get("start_date"),
                    "state": elem.get("state"),
                    "logical_date": date_value,
                }

                dag_run = DagRun(**kwargs)
                # DagRun's constructor takes no end date, so it is set on the built run
                dag_run.end_date = elem.get("end_date")
                dag_runs.append(dag_run)

            self._status_cache_dag_id = dag_id
            self._status_cache_runs = dag_runs
            return dag_runs  # noqa: TRY300
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(
                f"Could not get pipeline status for {dag_id}. "
                f"This might be due to Airflow version incompatibility - {exc}"
            )
            return []

    def get_task_instances(
        self,
        dag_id: str,
        run_ids: list[str],
        serialized_tasks: list[AirflowTask],
    ) -> dict[str, list[OMTaskInstance]]:
        """
        Fetch all TaskInstances for the given DAG and run IDs in a single query,
        returning a dict keyed by run_id. This avoids an N+1 pattern where a
        separate query was previously fired for each DagRun.
        """
        serialized_tasks_ids = {task.task_id for task in serialized_tasks}
        result: dict[str, list[OMTaskInstance]] = defaultdict(list)

        # Short-circuit: avoid building and executing a query with an empty
        # IN(...) list - unnecessary DB round-trip and rejected by some SQL
        # dialects. Caller (yield_pipeline_status) already guards this, but
        # defend at the boundary as well.
        if not run_ids:
            return result

        try:
            task_instance_list = (
                self.session.query(
                    TaskInstance.task_id,
                    TaskInstance.state,
                    TaskInstance.start_date,
                    TaskInstance.end_date,
                    TaskInstance.run_id,
                )
                .filter(
                    TaskInstance.dag_id == dag_id,
                    TaskInstance.run_id.in_(run_ids),
                    # updating old runs flag deleted tasks as `removed`
                    TaskInstance.state != AirflowTaskStatus.REMOVED.value,
                )
                .all()
            )
            for elem in task_instance_list:
                # Be defensive per-row: a single malformed/missing value must
                # not abort the whole batch. Log and continue so the rest of
                # the DAG's task instances still get ingested.
                try:
                    row = elem._asdict()
                    task_id = row.get("task_id")
                    run_id = row.get("run_id")
                    if not task_id or not run_id:
                        logger.debug(
                            f"Skipping TaskInstance row with missing task_id/run_id for dag_id={dag_id}: {row}"
                        )
                        continue
                    if task_id not in serialized_tasks_ids:
                        continue
                    result[run_id].append(
                        OMTaskInstance(
                            task_id=task_id,
                            state=row.get("state"),
                            start_date=row.get("start_date"),
                            end_date=row.get("end_date"),
                        )
                    )
                except Exception as row_exc:
                    logger.debug(traceback.format_exc())
                    logger.warning(f"Skipping malformed TaskInstance row for dag_id={dag_id}: {row_exc}")
                    continue
        except Exception as exc:
            logger.debug(traceback.format_exc())
            logger.warning(
                f"Tried to get TaskInstances for run_ids. The run_id column "
                f"might not be available in older Airflow DB schemas - {exc}."
            )

        return result

    def yield_pipeline_status(self, pipeline_details: AirflowDagDetails) -> Iterable[Either[OMetaPipelineStatus]]:
        try:
            dag_run_list = self.get_pipeline_status(pipeline_details.dag_id)

            # Filter eligible DagRuns once. task_names is empty when the DAG
            # has no tasks in the current context, in which case we skip the
            # DB round trip entirely.
            task_names = self.context.get().task_names
            eligible_runs = [dag_run for dag_run in dag_run_list if dag_run.run_id and task_names]

            # Chunk run_ids so we never send an unbounded IN(...) list to the
            # DB and so we can stream per-run statuses without buffering every
            # TaskInstance for the whole DAG in memory at once. A failure in
            # one chunk is logged and the remaining chunks still emit.
            for start in range(0, len(eligible_runs), _TASK_INSTANCE_RUN_ID_CHUNK_SIZE):
                chunk = eligible_runs[start : start + _TASK_INSTANCE_RUN_ID_CHUNK_SIZE]
                try:
                    tasks_by_run_id = self.get_task_instances(
                        dag_id=pipeline_details.dag_id,
                        run_ids=[dag_run.run_id for dag_run in chunk],
                        serialized_tasks=pipeline_details.tasks,
                    )
                except Exception as chunk_exc:
                    # Preserve pre-PR safe-fallback behaviour: if the bulk
                    # TaskInstance fetch fails for this chunk, still yield a
                    # PipelineStatus per DagRun with an empty task list
                    # instead of silently dropping whole runs. This matches
                    # the prior per-run loop where a DB error produced empty
                    # tasks but runs were still emitted.
                    logger.debug(traceback.format_exc())
                    logger.warning(
                        f"Failed TaskInstance chunk for "
                        f"{pipeline_details.dag_id} "
                        f"(runs {start}-{start + len(chunk)}) - {chunk_exc}"
                    )
                    tasks_by_run_id = {}

                for dag_run in chunk:
                    tasks = tasks_by_run_id.get(dag_run.run_id, [])

                    task_statuses = [
                        TaskStatus(
                            name=task.task_id,
                            executionStatus=STATUS_MAP.get(task.state or "", StatusType.Pending.value),
                            startTime=datetime_to_ts(task.start_date),
                            endTime=datetime_to_ts(task.end_date),  # Might be None for running tasks
                        )  # Log link might not be present in all Airflow versions
                        for task in tasks
                        if task.task_id in task_names
                    ]

                    # DagRun objects are built with logical_date (SDK is Airflow 3.x)
                    # Fall back to start_date if logical_date is None (e.g. manually triggered runs)
                    execution_date = dag_run.logical_date or dag_run.start_date
                    timestamp = datetime_to_ts(execution_date)
                    if timestamp is None:
                        logger.warning(
                            f"Skipping pipeline status for run {dag_run.run_id}: "
                            "both logical_date and start_date are None"
                        )
                        continue
                    pipeline_status = PipelineStatus(
                        executionId=dag_run.run_id,
                        taskStatus=task_statuses,
                        executionStatus=STATUS_MAP.get(dag_run.state, StatusType.Pending.value),
                        timestamp=Timestamp(timestamp),
                        startTime=run_start_time(dag_run.start_date, dag_run.queued_at),
                        endTime=run_time(dag_run.end_date),
                    )
                    pipeline_fqn = fqn.build(
                        metadata=self.metadata,
                        entity_type=Pipeline,
                        service_name=self.context.get().pipeline_service,
                        pipeline_name=self.context.get().pipeline,
                    )
                    yield Either(
                        right=OMetaPipelineStatus(
                            pipeline_fqn=pipeline_fqn,
                            pipeline_status=pipeline_status,
                        )
                    )
        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=f"{pipeline_details.dag_id} Pipeline Status",
                    error=f"Wild error trying to extract status from DAG {pipeline_details.dag_id} - {exc}.",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _resolve_dag_data(
        self,
        raw_data: Any | None,
        dag_id: str,
        compressed_data: bytes | None,
    ) -> Any | None:
        if raw_data is not None:
            return raw_data
        if compressed_data is None:
            return None
        try:
            return json.loads(zlib.decompress(compressed_data))
        except (zlib.error, json.JSONDecodeError, ValueError, MemoryError) as exc:
            logger.warning(
                f"Failed to read serialized DAG data for '{dag_id}'. "
                f"Ensure COMPRESS_SERIALIZED_DAGS uses zlib compression (the Airflow default): {exc}"
            )
            return None

    def get_pipelines_list(self) -> Iterable[AirflowDagDetails]:
        """
        List all DAGs from the metadata db.

        We are using the SerializedDagModel as it helps
        us retrieve all the task and inlets/outlets information
        """

        self._dag_listing_complete = True
        json_data_column = (
            SerializedDagModel._data  # For 2.3.0 onwards # pylint: disable=protected-access
            if hasattr(SerializedDagModel, "_data")
            else SerializedDagModel.data  # For 2.2.5 and 2.1.4
        )

        # Get the timestamp column for ordering (use last_updated if available, otherwise created_at)
        timestamp_column = (
            SerializedDagModel.last_updated
            if hasattr(SerializedDagModel, "last_updated")
            else SerializedDagModel.created_at
        )

        # Create subquery to get the latest timestamp for each DAG
        # This handles cases where multiple versions exist in serialized_dag table
        latest_dag_subquery = (
            self.session.query(
                SerializedDagModel.dag_id,
                func.max(timestamp_column).label("max_timestamp"),
            )
            .group_by(SerializedDagModel.dag_id)
            .subquery()
        )

        compressed_col: SQLColumnExpression = (  # pyright: ignore[reportAssignmentType]
            SerializedDagModel._data_compressed  # pylint: disable=protected-access
            if hasattr(SerializedDagModel, "_data_compressed")
            else literal(None)
        )

        if hasattr(SerializedDagModel, "fileloc"):
            session_query = self.session.query(  # pyright: ignore[reportCallIssue]
                SerializedDagModel.dag_id,
                json_data_column,
                SerializedDagModel.fileloc,
                compressed_col,
                DagModel.is_paused,
            ).join(
                latest_dag_subquery,
                and_(
                    SerializedDagModel.dag_id == latest_dag_subquery.c.dag_id,
                    timestamp_column == latest_dag_subquery.c.max_timestamp,
                ),
            )
            dag_model_join = (
                session_query.outerjoin if self.source_config.includeUnDeployedPipelines else session_query.join
            )
            session_query = dag_model_join(
                DagModel,
                SerializedDagModel.dag_id == DagModel.dag_id,
            )
        else:
            session_query = (
                self.session.query(  # pyright: ignore[reportCallIssue]
                    SerializedDagModel.dag_id,
                    json_data_column,
                    DagModel.fileloc,
                    compressed_col,
                    DagModel.is_paused,
                )
                .join(
                    latest_dag_subquery,
                    and_(
                        SerializedDagModel.dag_id == latest_dag_subquery.c.dag_id,
                        timestamp_column == latest_dag_subquery.c.max_timestamp,
                    ),
                )
                .join(
                    DagModel,
                    SerializedDagModel.dag_id == DagModel.dag_id,
                )
            )

        if not self.source_config.includeUnDeployedPipelines:
            session_query = session_query.filter(
                DagModel.is_paused == False  # pylint: disable=singleton-comparison  # noqa: E712
            )
        limit = 100  # Number of records per batch
        offset = 0  # Start

        while True:
            paginated_query = session_query.order_by(SerializedDagModel.dag_id.asc()).limit(limit).offset(offset)
            try:
                results = paginated_query.all()
            except Exception as exc:
                logger.debug(traceback.format_exc())
                logger.warning(f"Error fetching DAG page at offset {offset} - {exc}")
                self.status.failed(
                    StackTraceError(
                        name="Airflow DAG Pagination",
                        error=f"Error fetching DAG page at offset {offset}: {exc}",
                        stackTrace=traceback.format_exc(),
                    )
                )
                self._dag_listing_complete = False
                break
            if not results:
                break
            for serialized_dag in results:
                try:
                    pipeline_state = PipelineState.Inactive.value if serialized_dag[4] else PipelineState.Active.value

                    raw_data = self._resolve_dag_data(serialized_dag[1], serialized_dag[0], serialized_dag[3])
                    if raw_data is None:
                        logger.warning("No serialized data available for dag %s, skipping", serialized_dag[0])
                        continue
                    data = raw_data.get("dag")
                    if data is None:
                        logger.warning("Missing 'dag' key in serialized data for dag %s, skipping", serialized_dag[0])
                        continue
                    dag = AirflowDagDetails(
                        dag_id=serialized_dag[0],
                        fileloc=serialized_dag[2],
                        data=AirflowDag.model_validate(raw_data),
                        max_active_runs=data.get("max_active_runs", None),
                        description=data.get("_description", None),
                        start_date=data.get("start_date", None),
                        state=pipeline_state,
                        tasks=list(map(self._extract_serialized_task, data.get("tasks", []))),
                        schedule_interval=get_schedule_interval(data),
                        owner=self.fetch_dag_owners(data),
                    )

                    yield dag
                except ValidationError as err:
                    logger.debug(traceback.format_exc())
                    logger.warning(f"Error building pydantic model for {serialized_dag[0]} - {err}")
                    self.status.failed(
                        StackTraceError(
                            name=serialized_dag[0],
                            error=f"Error building pydantic model for DAG '{serialized_dag[0]}': {err}",
                            stackTrace=traceback.format_exc(),
                        )
                    )
                except Exception as err:
                    logger.debug(traceback.format_exc())
                    logger.warning(f"Wild error yielding dag {serialized_dag[0]} - {err}")
                    self.status.failed(
                        StackTraceError(
                            name=serialized_dag[0],
                            error=f"Wild error yielding DAG '{serialized_dag[0]}': {err}",
                            stackTrace=traceback.format_exc(),
                        )
                    )

            offset += limit

    def mark_pipelines_as_deleted(self) -> Iterable[Either[DeleteEntity]]:
        if not self._dag_listing_complete:
            logger.warning(
                "Skipping stale-pipeline deletion: DAG listing was incomplete due to a "
                "page-fetch error, so the live set is partial and would delete DAGs that "
                "still exist."
            )
            return
        yield from super().mark_pipelines_as_deleted()

    def fetch_dag_owners(self, data) -> str | None:
        """
        In Airflow, ownership is defined as:
        - `default_args`: Applied to all tasks and available on the DAG payload
        - `owners`: Applied at the tasks. In Airflow's source code, DAG ownership is then a
          list joined with the owners of all the tasks.

        We will pick the owner from the tasks that appears in most tasks,
        or fall back to the default_args owner if available.
        """
        try:
            if not self.source_config.includeOwners:
                return None

            tasks = data.get("tasks", [])
            task_owners = []

            # Handle default_args.owner (wrapped or not)
            default_args = data.get("default_args", {})
            if isinstance(default_args, dict) and "__var" in default_args:
                default_args = default_args["__var"]
            default_owner = default_args.get("owner")

            for task in tasks:
                # Flatten serialized task
                task_data = task.get("__var") if isinstance(task, dict) and "__var" in task else task

                owner = task_data.get("owner") or default_owner

                if owner:
                    task_owners.append(owner)

            if task_owners:
                most_common_owner, _ = Counter(task_owners).most_common(1)[0]
                return most_common_owner

            return default_owner  # noqa: TRY300

        except Exception as exc:
            self.status.warning(data.get("dag_id"), f"Could not extract owner information due to {exc}")
        return None

    def get_pipeline_name(self, pipeline_details: SerializedDAG) -> str:
        """
        Get Pipeline Name
        """
        return pipeline_details.dag_id

    def get_pipeline_state(self, pipeline_details: AirflowDagDetails) -> PipelineState | None:
        """
        Return the state of the DAG
        """
        return PipelineState[pipeline_details.state]

    @staticmethod
    def _task_description(task: BaseOperator) -> Markdown | None:
        """
        Pick the first populated doc field Airflow exposes for a task.
        """
        doc = next(
            (doc for doc in (task.doc_md, task.doc, task.doc_json, task.doc_yaml, task.doc_rst) if doc),
            None,
        )
        return Markdown(doc) if doc else None

    def get_tasks_from_dag(self, dag: AirflowDagDetails, host_port: str) -> list[Task]:
        """
        Obtain the tasks from a SerializedDAG
        :param dag: AirflowDagDetails
        :param host_port: service host
        :return: List of tasks
        """
        return [
            Task(  # pyright: ignore[reportCallIssue]
                name=task.task_id,
                description=self._task_description(task),
                sourceUrl=SourceUrl(
                    (  # noqa: UP034
                        f"{clean_uri(host_port)}/dags/{quote(dag.dag_id)}/tasks/{quote(task.task_id)}"
                        if self.is_remote_airflow_3
                        else f"{clean_uri(host_port)}/taskinstance/list/"
                        f"?_flt_3_dag_id={quote(dag.dag_id)}&_flt_3_task_id={quote(task.task_id)}"
                    )
                ),
                downstreamTasks=(list(task.downstream_task_ids) if task.downstream_task_ids else []),
                startDate=task.start_date.isoformat() if task.start_date else None,
                endDate=task.end_date.isoformat() if task.end_date else None,
                taskType=task.task_type,
                owners=self.get_owner(task.owner),
            )
            for task in cast(Iterable[BaseOperator], dag.tasks)  # noqa: TC006
        ]

    def get_owner(self, owner) -> EntityReferenceList | None:
        """
        Fetching users by name via ES to keep things as fast as possible.

        We use the `owner` field since it's the onw used by Airflow to showcase
        the info in its UI. In other connectors we might use the mail (e.g., in Looker),
        but we use name here to be consistent with Airflow itself.

        If data is not indexed, we can live without this information
        until the next run.
        """
        try:
            return self.metadata.get_reference_by_name(name=owner, is_owner=True)
        except Exception as exc:
            logger.warning(f"Error while getting details of user {owner} - {exc}")
        return None

    def yield_pipeline(self, pipeline_details: AirflowDagDetails) -> Iterable[Either[CreatePipelineRequest]]:
        """
        Convert a DAG into a Pipeline Entity
        :param pipeline_details: SerializedDAG from airflow metadata DB
        :return: Create Pipeline request with tasks
        """

        try:
            # Airflow 2.x uses /dags/dag_id/grid, Airflow 3.x uses /dags/dag_id
            if self.is_remote_airflow_3:
                source_url = f"{clean_uri(self.service_connection.hostPort)}/dags/{pipeline_details.dag_id}"
            else:
                source_url = f"{clean_uri(self.service_connection.hostPort)}/dags/{pipeline_details.dag_id}/grid"
            pipeline_state = self.get_pipeline_state(pipeline_details)

            pipeline_request = CreatePipelineRequest(
                name=EntityName(pipeline_details.dag_id),
                description=(Markdown(pipeline_details.description) if pipeline_details.description else None),
                sourceUrl=SourceUrl(source_url),
                state=pipeline_state,
                concurrency=pipeline_details.max_active_runs,
                pipelineLocation=pipeline_details.fileloc,
                startDate=(pipeline_details.start_date.isoformat() if pipeline_details.start_date else None),
                tasks=self.get_tasks_from_dag(pipeline_details, self.service_connection.hostPort),
                service=FullyQualifiedEntityName(self.context.get().pipeline_service),
                owners=self.get_owner(pipeline_details.owner),
                scheduleInterval=pipeline_details.schedule_interval,
                tags=self.get_tag_by_fqn(self.get_pipeline_fqn(pipeline_details)),
            )
            yield Either(right=pipeline_request)
            self.register_record(pipeline_request=pipeline_request)
            self.context.get().task_names = {task.name for task in pipeline_request.tasks or []}
        except TypeError as err:
            self.context.get().task_names = set()
            yield Either(
                left=StackTraceError(
                    name=pipeline_details.dag_id,
                    error=(
                        f"Error building DAG information from {pipeline_details}. There might be Airflow version"
                        f" incompatibilities - {err}"
                    ),
                    stackTrace=traceback.format_exc(),
                )
            )
        except ValidationError as err:
            self.context.get().task_names = set()
            yield Either(
                left=StackTraceError(
                    name=pipeline_details.dag_id,
                    error=f"Error building pydantic model for {pipeline_details} - {err}",
                    stackTrace=traceback.format_exc(),
                )
            )

        except Exception as err:
            self.context.get().task_names = set()
            yield Either(
                left=StackTraceError(
                    name=pipeline_details.dag_id,
                    error=f"Wild error ingesting pipeline {pipeline_details} - {err}",
                    stackTrace=traceback.format_exc(),
                )
            )

    def _set_observability_context(
        self,
        pipeline_entity: Pipeline | None = None,
        table_fqns: list[str] | None = None,
        latest_dag_run: DagRun | None = None,
    ) -> None:
        """
        Publish everything the observability stage reads. The topology context is
        shared across sibling DAGs, so every path through lineage -- including the
        early returns -- has to write all three, or the previous DAG's tables get
        attributed to this one.
        """
        self.context.get().current_pipeline_entity = pipeline_entity  # pyright: ignore[reportAttributeAccessIssue]
        self.context.get().current_table_fqns = table_fqns or []  # pyright: ignore[reportAttributeAccessIssue]
        self.context.get().latest_dag_run = latest_dag_run  # pyright: ignore[reportAttributeAccessIssue]

    def yield_pipeline_lineage_details(
        self, pipeline_details: AirflowDagDetails
    ) -> Iterable[Either[AddLineageRequest]]:
        """
        Parse xlets and add lineage between Pipelines and Tables
        :param pipeline_details: SerializedDAG from airflow metadata DB
        :return: Lineage from inlets and outlets
        """

        # Reset before anything that can return or raise: the context is shared across
        # sibling DAGs, so leaving the previous DAG's values in place -- on the early
        # return below, or on a failure the topology runner swallows -- would attribute
        # its tables to this one.
        self._set_observability_context()

        # If the context is not set because of an error upstream,
        # we don't want to continue the processing
        pipeline_fqn = fqn.build(
            metadata=self.metadata,
            entity_type=Pipeline,
            service_name=self.context.get().pipeline_service,
            pipeline_name=self.context.get().pipeline,
        )

        pipeline_entity = self.metadata.get_by_name(entity=Pipeline, fqn=pipeline_fqn)
        if not pipeline_entity:
            return

        lineage_details = LineageDetails(
            pipeline=EntityReference(
                id=pipeline_entity.id.root,
                type=ENTITY_REFERENCE_TYPE_MAP[Pipeline.__name__],
            ),
            source=LineageSource.PipelineLineage,
        )

        dag_runs = self.get_pipeline_status(pipeline_details.dag_id)

        xlets: list[XLets] = get_xlets_from_dag(dag=pipeline_details) if pipeline_details else []

        table_fqns = []
        for xlet in xlets:
            for from_xlet in xlet.inlets or []:
                from_entity = self.metadata.get_by_name(entity=from_xlet.entity, fqn=from_xlet.fqn)
                if from_entity:
                    # Track table FQNs for observability
                    if from_xlet.entity == Table and from_xlet.fqn not in table_fqns:
                        table_fqns.append(from_xlet.fqn)
                        self.cache_table_entity(from_entity)

                    for to_xlet in xlet.outlets or []:
                        to_entity = self.metadata.get_by_name(entity=to_xlet.entity, fqn=to_xlet.fqn)
                        if to_entity:
                            # Track table FQNs for observability
                            if to_xlet.entity == Table and to_xlet.fqn not in table_fqns:
                                table_fqns.append(to_xlet.fqn)
                                self.cache_table_entity(to_entity)

                            lineage = AddLineageRequest(
                                edge=EntitiesEdge(
                                    fromEntity=EntityReference(
                                        id=from_entity.id,
                                        type=ENTITY_REFERENCE_TYPE_MAP[from_xlet.entity.__name__],
                                    ),
                                    toEntity=EntityReference(
                                        id=to_entity.id,
                                        type=ENTITY_REFERENCE_TYPE_MAP[to_xlet.entity.__name__],
                                    ),
                                    lineageDetails=lineage_details,
                                )
                            )
                            yield Either(right=lineage)
                        else:
                            logger.warning(
                                f"Lineage skipped: Outlet entity not found in OpenMetadata. "
                                f"Entity type: [{to_xlet.entity.__name__}], "
                                f"FQN: [{to_xlet.fqn}], "
                                f"Pipeline: [{pipeline_entity.fullyQualifiedName.root}]. "
                                f"Ensure the entity exists in OpenMetadata before running lineage ingestion."
                            )
                else:
                    logger.warning(
                        f"Lineage skipped: Inlet entity not found in OpenMetadata. "
                        f"Entity type: [{from_xlet.entity.__name__}], "
                        f"FQN: [{from_xlet.fqn}], "
                        f"Pipeline: [{pipeline_entity.fullyQualifiedName.root}]. "
                        f"Ensure the entity exists in OpenMetadata before running lineage ingestion."
                    )

        # Published only once every table is known. `get_pipeline_status` orders runs
        # newest-first, and the server keys observability by pipeline FQN, so the newest
        # run is the only one that ends up stored.
        self._set_observability_context(
            pipeline_entity=pipeline_entity,
            table_fqns=table_fqns,
            latest_dag_run=dag_runs[0] if dag_runs else None,
        )

    def _build_observability_from_dag_run(
        self,
        dag_run: DagRun,
        pipeline_entity: Pipeline,
        schedule_interval: str | None = None,
    ) -> PipelineObservability:
        """Build PipelineObservability object from DagRun data."""
        # DagRun objects are built with logical_date (SDK is Airflow 3.x)
        execution_date = dag_run.logical_date

        return PipelineObservability(
            pipeline=EntityReference(
                id=(pipeline_entity.id.root if hasattr(pipeline_entity.id, "root") else pipeline_entity.id),
                type="pipeline",
                fullyQualifiedName=(
                    pipeline_entity.fullyQualifiedName.root
                    if hasattr(pipeline_entity.fullyQualifiedName, "root")
                    else str(pipeline_entity.fullyQualifiedName)
                ),
            ),
            scheduleInterval=schedule_interval,
            startTime=(Timestamp(datetime_to_ts(dag_run.start_date)) if dag_run.start_date else None),
            endTime=(Timestamp(datetime_to_ts(execution_date)) if execution_date else None),
            lastRunTime=(Timestamp(datetime_to_ts(execution_date)) if execution_date else None),
            lastRunStatus=STATUS_MAP.get(dag_run.state, StatusType.Pending.value),
        )

    def get_table_pipeline_observability(
        self, pipeline_details: AirflowDagDetails
    ) -> Iterable[dict[str, list[PipelineObservability]]]:
        """
        Build observability for the tables this DAG touches.

        A ``(table, pipeline)`` observability record is fully determined by this one
        DAG, and the server upserts it under ``table.pipelineObservability.<pipelineFqn>``
        keyed on the pipeline FQN. So exactly one record per table is emitted, built
        from the newest run -- replaying earlier DAGs or older runs here only rewrites
        rows that are already correct.
        """
        try:
            ctx = self.context.get()

            pipeline_entity = getattr(ctx, "current_pipeline_entity", None)
            table_fqns = getattr(ctx, "current_table_fqns", None)
            latest_dag_run = getattr(ctx, "latest_dag_run", None)

            if not (pipeline_entity and table_fqns and latest_dag_run):
                logger.debug("No observability data to emit for dag %s", pipeline_details.dag_id)
                return

            try:
                observability = self._build_observability_from_dag_run(
                    dag_run=latest_dag_run,
                    pipeline_entity=pipeline_entity,
                    schedule_interval=pipeline_details.schedule_interval,
                )
            except Exception as exc:
                logger.warning(
                    "Failed to build observability for dag run %s of %s: %s",
                    latest_dag_run.run_id,
                    pipeline_details.dag_id,
                    exc,
                )
                logger.debug(traceback.format_exc())
                return

            table_pipeline_map: dict[str, list[PipelineObservability]] = {
                table_fqn: [observability] for table_fqn in table_fqns
            }

            logger.info(
                "Pipeline observability extraction complete for %s: %s tables",
                pipeline_details.dag_id,
                len(table_pipeline_map),
            )

            yield table_pipeline_map

        except Exception as exc:
            logger.error(
                "Failed to extract pipeline observability data for %s: %s",
                pipeline_details.dag_id,
                exc,
            )
            logger.debug(traceback.format_exc())

    def close(self):
        self.session.close()
        super().close()
