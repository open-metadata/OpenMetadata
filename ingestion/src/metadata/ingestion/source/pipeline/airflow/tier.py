#  Copyright 2026 Collate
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
A DAG tag `Tier.<name>`, such as `Tier.Tier1`, sets the pipeline's Tier
(ADR:2026-12-21-an-airflow-dag-tier-tag-sets-the-pipeline-tier).
Shared by the Airflow database and REST API sources.
"""

import traceback
from abc import abstractmethod
from collections.abc import Iterable
from typing import TYPE_CHECKING, Any

from cachetools import LRUCache

from metadata.generated.schema.entity.classification.tag import Tag
from metadata.generated.schema.entity.data.pipeline import Pipeline
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.type.tagLabel import (
    LabelType,
    State,
    TagFQN,
    TagLabel,
    TagSource,
)
from metadata.ingestion.api.models import Either
from metadata.ingestion.models.patch_request import PatchRequest
from metadata.utils import fqn
from metadata.utils.logger import ingestion_logger

logger = ingestion_logger()

TIER_CLASSIFICATION = "Tier"
TIER_PREFIX = f"{TIER_CLASSIFICATION}{fqn.FQN_SEPARATOR}"
# Distinct `Tier.<name>` values seen in a run; a run names a handful at most
TIER_CACHE_SIZE = 256


def is_tier(tag: TagLabel) -> bool:
    """A Tier label. A glossary term under a glossary named `Tier` is not one"""
    return tag.source == TagSource.Classification and tag.tagFQN.root.startswith(TIER_PREFIX)


class DagTierMixin:
    """
    Sets a pipeline's Tier from its DAG's `Tier.<name>` tag. Mixed into a PipelineServiceSource,
    whose `metadata`, `source_config` and `get_pipeline_fqn` it uses.
    """

    metadata: Any
    source_config: Any

    if TYPE_CHECKING:
        # Provided by PipelineServiceSource. Declared only for the type checker: the mixin comes
        # first in the MRO, so a stub here would shadow the real method

        def get_pipeline_fqn(self, pipeline_details: Any) -> str: ...

    @abstractmethod
    def dag_tags(self, pipeline_details: Any) -> list[str]:
        """The DAG's tags"""

    @property
    def _tier_labels(self) -> LRUCache:
        """Per source, not per class, so two sources in one process do not share it. Created
        with setdefault so two worker threads touching it first get the same cache"""
        state = vars(self)
        if "_tier_label_cache" not in state:
            state.setdefault("_tier_label_cache", LRUCache(maxsize=TIER_CACHE_SIZE))
        return state["_tier_label_cache"]

    def non_tier_tags(self, tags: list[str]) -> list[str]:
        """The DAG tags that are not a Tier: those stay Airflow tags"""
        return [tag for tag in tags if not self.tier_label(tag)]

    def tier_label(self, tag_name: str) -> TagLabel | None:
        """
        The Tier a DAG tag names, such as `Tier.Tier1`. None when the tag is not a Tier tag, or
        names a Tier that does not exist: such a tag stays an Airflow tag. Never looked up when
        the workflow does not ingest tags.
        """
        classification, _, tier = tag_name.partition(fqn.FQN_SEPARATOR)
        if not self.source_config.includeTags or classification.lower() != TIER_CLASSIFICATION.lower() or not tier:
            return None
        # The exact spelling: the server may match names case-sensitively, so a miss on one
        # spelling says nothing about another
        key = tier
        if key not in self._tier_labels:
            try:
                tag = self.metadata.get_by_name(entity=Tag, fqn=f"{TIER_PREFIX}{tier}")
            except Exception as exc:
                # Not cached: a later DAG retries. This DAG keeps the tag as an Airflow tag
                logger.warning("Could not look up the Tier for DAG tag [%s]: %s", tag_name, exc)
                return None
            if tag is None:
                logger.warning("DAG tag [%s] names no existing Tier; it is ingested as an Airflow tag", tag_name)
            # The stored FQN, not the DAG's spelling, so the label compares equal to the stored one
            self._tier_labels[key] = (
                TagLabel(
                    tagFQN=TagFQN(tag.fullyQualifiedName),
                    labelType=LabelType.Automated,
                    state=State.Confirmed,
                    source=TagSource.Classification,
                )
                if tag is not None and tag.fullyQualifiedName
                else None
            )
        return self._tier_labels[key]

    def _dag_tier(self, pipeline_details: Any) -> TagLabel | None:
        """The one Tier the DAG's tags declare. A DAG that declares several sets none"""
        labels = (self.tier_label(tag) for tag in self.dag_tags(pipeline_details))
        tiers = {label.tagFQN.root: label for label in labels if label}
        if len(tiers) > 1:
            logger.warning("DAG [%s] declares several Tiers %s; none is set", pipeline_details.dag_id, sorted(tiers))
        return next(iter(tiers.values())) if len(tiers) == 1 else None

    def yield_pipeline_tier(self, pipeline_details: Any) -> Iterable[Either[PatchRequest]]:
        """
        Set the pipeline's Tier from a `Tier.<name>` DAG tag. The DAG wins over a Tier already on
        the pipeline, as dbt's tier does over a table's. Removing the tag from the DAG leaves the
        Tier in place.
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
            stored = {tag.tagFQN.root for tag in tags if is_tier(tag)}
            if tier and pipeline and stored != {tier.tagFQN.root}:
                yield Either(
                    left=None,
                    right=PatchRequest(
                        original_entity=pipeline,
                        new_entity=pipeline.model_copy(
                            update={"tags": [tag for tag in tags if not is_tier(tag)] + [tier]}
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
