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
Mixin class containing ingestion pipeline specific methods

To be used by OpenMetadata class
"""

from typing import TYPE_CHECKING, Any
from uuid import UUID

from metadata.generated.schema.api.services.ingestionPipelines.lookupIngestionPipelineCheckpoints import (
    LookupIngestionPipelineCheckpoints,
)
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipeline import (
    IngestionPipeline,
    PipelineStatus,
)
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipelineCheckpoint import (
    IngestionPipelineCheckpoint,
)
from metadata.generated.schema.entity.services.ingestionPipelines.ingestionPipelineCheckpointSummary import (
    IngestionPipelineCheckpointSummary,
)
from metadata.generated.schema.entity.services.ingestionPipelines.pipelineServiceClientResponse import (
    PipelineServiceClientResponse,
)
from metadata.ingestion.api.parser import parse_ingestion_pipeline_config_gracefully
from metadata.ingestion.ometa.client import REST
from metadata.ingestion.ometa.utils import quote
from metadata.utils.logger import ometa_logger

logger = ometa_logger()


class OMetaIngestionPipelineMixin:
    """
    OpenMetadata API methods related to ingestion pipeline.

    To be inherited by OpenMetadata
    """

    client: REST
    if TYPE_CHECKING:

        @staticmethod
        def get_suffix(entity: type) -> str: ...

    def create_or_update_pipeline_status(
        self, ingestion_pipeline_fqn: str, pipeline_status: PipelineStatus, *, retries: int | None = None
    ) -> None:
        """
        PUT create or update pipeline status

        :param ingestion_pipeline_fqn: Ingestion Pipeline FQN
        :param pipeline_status: Pipeline Status data to add
        """
        resp = self.client.put(
            f"{self.get_suffix(IngestionPipeline)}/{quote(ingestion_pipeline_fqn)}/pipelineStatus",
            data=pipeline_status.model_dump_json(),
            **({"retries": retries} if retries is not None else {}),
        )
        logger.debug(f"Created Pipeline Status for pipeline {ingestion_pipeline_fqn}: {pipeline_status}")
        return resp

    def get_pipeline_status(
        self, ingestion_pipeline_fqn: str, pipeline_status_run_id: str, *, retries: int | None = None
    ) -> PipelineStatus | None:
        """
        GET pipeline status

        :param ingestion_pipeline_fqn: Ingestion Pipeline FQN
        :param pipeline_status_run_id: Pipeline Status run id
        """
        path = (
            f"{self.get_suffix(IngestionPipeline)}/"
            f"{quote(ingestion_pipeline_fqn)}/pipelineStatus/{pipeline_status_run_id}"
        )
        if retries is None:
            resp = self.client.get(path)
        else:
            resp = self.client.get(path, retries=retries)
        if resp:
            return PipelineStatus(**resp)
        return None

    def run_pipeline(self, ingestion_pipeline_id: str) -> PipelineServiceClientResponse:
        """Run ingestion pipeline workflow

        Args:
            ingestion_pipeline_id (str): ingestion pipeline uuid

        Returns:
            PipelineServiceClientResponse: the trigger response from the pipeline service client
        """
        resp = self.client.post(f"{self.get_suffix(IngestionPipeline)}/trigger/{ingestion_pipeline_id}")

        return PipelineServiceClientResponse.model_validate(resp)

    def get_pipeline_status_between_ts(
        self,
        ingestion_pipeline_fqn: str,
        start_ts: int,
        end_ts: int,
    ) -> list[PipelineStatus] | None:
        """Get pipeline status between timestamp

        Args:
            ingestion_pipeline_fqn (str): pipeline fqn
            start_ts (int): start_ts
            end_ts (int): end_ts
        """

        params = {"startTs": start_ts, "endTs": end_ts}

        resp = self.client.get(
            f"{self.get_suffix(IngestionPipeline)}/{quote(ingestion_pipeline_fqn)}/pipelineStatus",
            data=params,
        )

        if resp:
            return [PipelineStatus.model_validate(status) for status in resp.get("data")]
        return None

    def get_ingestion_pipeline_by_name(
        self,
        fields: list[str] | None = None,
        params: dict[str, str] | None = None,
    ) -> IngestionPipeline | None:
        """
        Get ingestion pipeline statues based on name

        Args:
            name (str): Ingestion Pipeline Name
            fields (List[str]): List of all the fields
        """
        fields_str = "?fields=" + ",".join(fields) if fields else ""
        resp = self.client.get(
            f"{self.get_suffix(IngestionPipeline)}{fields_str}",
            data=params,
        )

        if hasattr(resp, "sourceConfig"):
            return parse_ingestion_pipeline_config_gracefully(resp)

        return None

    def extract_pipeline_id_from_fqn(self, ingestion_pipeline_fqn: str) -> str | None:
        """
        Extract pipeline ID from FQN by fetching the pipeline entity

        Args:
            ingestion_pipeline_fqn (str): Fully qualified name of the ingestion pipeline

        Returns:
            Optional[str]: Pipeline ID if found, None otherwise
        """
        try:
            pipeline = self.get_by_name(entity=IngestionPipeline, fqn=ingestion_pipeline_fqn)
            if pipeline and hasattr(pipeline, "id"):
                return str(pipeline.id.root if hasattr(pipeline.id, "root") else pipeline.id)
        except Exception as e:
            logger.error(f"Failed to extract pipeline ID from FQN {ingestion_pipeline_fqn}: {e}")
        return None

    def _checkpoint_request(
        self,
        method: str,
        fqn: str,
        run_id: str,
        suffix: str,
        data: dict[str, Any] | None = None,
        timeout: tuple[int, int] = (3, 5),
    ) -> dict[str, Any]:
        path = f"{self.get_suffix(IngestionPipeline)}/{quote(fqn)}/checkpoints/{UUID(str(run_id))}/{suffix}"
        response = self.client._request(method, path, json=data, timeout=timeout, retries=0)
        if not isinstance(response, dict):
            raise TypeError("Checkpoint response must be an object")
        return response

    @staticmethod
    def _validate_checkpoint_counts(steps: dict[str, dict[str, int]]) -> None:
        if not isinstance(steps, dict) or any(
            not isinstance(counts, dict) or any(type(value) is not int for value in counts.values())
            for counts in steps.values()
        ):
            raise ValueError("Checkpoint counters must be integers")

    @classmethod
    def _parse_checkpoint(cls, response: dict[str, Any]) -> IngestionPipelineCheckpoint:
        checkpoint = IngestionPipelineCheckpoint.model_validate(response)
        if type(response["completed"]) is not bool:
            raise ValueError("Checkpoint completion must be a boolean")
        cls._validate_checkpoint_counts(response["steps"])
        return checkpoint

    def get_checkpoint_summary(self, fqn: str, run_id: str) -> IngestionPipelineCheckpointSummary:
        response = self._checkpoint_request("GET", fqn, run_id, "summary", timeout=(3, 60))
        summary = IngestionPipelineCheckpointSummary.model_validate(response)
        if type(response["completedCount"]) is not int:
            raise ValueError("Checkpoint completion count must be an integer")
        self._validate_checkpoint_counts(response["steps"])
        return summary

    def lookup_checkpoints(
        self, fqn: str, run_id: str, entity_type: str, entity_ids: list[str]
    ) -> dict[UUID, IngestionPipelineCheckpoint]:
        requested = {UUID(str(entity_id)) for entity_id in entity_ids}
        if len(entity_ids) > 100:
            raise ValueError("Checkpoint lookup is limited to 100 entities")
        request = LookupIngestionPipelineCheckpoints.model_validate(
            {"entityType": entity_type, "entityIds": [str(entity_id) for entity_id in requested]}
        )
        response = self._checkpoint_request("POST", fqn, run_id, "lookup", request.model_dump(mode="json"))
        result = {UUID(key): self._parse_checkpoint(value) for key, value in response.items()}
        if not result.keys() <= requested or any(str(value.runId.root) != str(run_id) for value in result.values()):
            raise ValueError("Checkpoint response does not match the requested entities and run")
        return result

    def put_checkpoint(
        self, fqn: str, run_id: str, entity_type: str, entity_id: str, checkpoint: IngestionPipelineCheckpoint
    ) -> IngestionPipelineCheckpoint:
        if str(checkpoint.runId.root) != str(run_id):
            raise ValueError("Checkpoint run does not match request")
        result = self._parse_checkpoint(
            self._checkpoint_request(
                "PUT", fqn, run_id, f"{entity_type}/{UUID(str(entity_id))}", checkpoint.model_dump(mode="json")
            )
        )
        if result != checkpoint:
            raise ValueError("Checkpoint acknowledgment does not match the saved snapshot")
        return result
