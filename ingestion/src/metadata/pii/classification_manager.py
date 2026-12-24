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
Classification run manager for auto-classification workflows.
"""

from collections import defaultdict
from functools import partial
from typing import Any, Protocol
from uuid import UUID

from pydantic import TypeAdapter, ValidationError

from metadata.generated.schema.entity.classification.classification import (
    Classification,
)
from metadata.generated.schema.entity.classification.tag import Tag
from metadata.ingestion.api.status import Status
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.utils.fqn import is_valid_entity_name, quote_name, split_raw_name, unquote_name
from metadata.utils.logger import profiler_logger
from metadata.utils.lru_cache import LRUCache

logger = profiler_logger()

_MAX_FQN_LENGTH = 3072  # basic.json#/definitions/fullyQualifiedEntityName
_ENABLED_FLAG = TypeAdapter(bool)
# ADR:2026-12-21-auto-classification-records-safe-loading-warnings
_SKIP_HISTORY_CAPACITY = 256


def _is_disabled(value: object) -> bool:
    try:
        return value is None or not _ENABLED_FLAG.validate_python(value)
    except ValidationError:
        return False


def _entity_name(value: object) -> str | None:
    return value if isinstance(value, str) and is_valid_entity_name(value) else None


def _fqn_parts(value: object) -> tuple[str, ...]:
    if not isinstance(value, str) or len(value) > _MAX_FQN_LENGTH:
        return ()
    parts = tuple(unquote_name(part) for part in split_raw_name(value))
    return parts if all(is_valid_entity_name(part) for part in parts) else ()


def _entity_id(value: object) -> UUID | None:
    if isinstance(value, str):
        try:
            return UUID(value)
        except ValueError:
            pass
    return None


class ClassificationManagerInterface(Protocol):
    def get_enabled_classifications(self, filter_names: list[str] | None = None) -> list[Classification]: ...

    def get_enabled_tags(self, classifications: list[Classification]) -> list[Tag]: ...


class ClassificationManager:
    """
    Manages which classifications and tags participate in auto-classification.
    Respects classification-level and tag-level configuration.
    """

    def __init__(self, metadata: OpenMetadata[Any, Any], status: Status | None = None):
        self.metadata: OpenMetadata[Any, Any] = metadata
        self._status = status
        self._skip_history = LRUCache[bool](_SKIP_HISTORY_CAPACITY)
        self._classification_cache: dict[str, list[Classification]] = defaultdict(list)
        self._tags_cache: dict[str, list[Tag]] = {}

    def _warn_skipped(self, kind: str, raw: dict[str, Any], names: tuple[str, ...]) -> None:
        identity = _entity_id(raw.get("id")) or names
        if identity:
            key = (kind, identity)
            if key in self._skip_history:
                return
            self._skip_history.put(key, True)

        identifier = ".".join(quote_name(name) for name in names)
        label = "".join(char for char in identifier[:_MAX_FQN_LENGTH] if char.isprintable()).strip()
        if kind == "tag":
            message = f"Could not load auto-classification tag {label or '(unknown)'}. Review its definition."
        else:
            message = (
                f"Could not load classification {label or '(unknown)'} for auto-classification. Review its definition."
            )
        logger.warning(message)
        if self._status is not None:
            self._status.warning(label or f"unknown {kind}", message)

    def _classification_skipped(self, filter_names: list[str] | None, row: object, _exc: Exception) -> None:
        raw = row if isinstance(row, dict) else {}
        config = raw.get("autoClassificationConfig")
        # A non-object row or malformed config gives no evidence that the definition is disabled.
        if isinstance(row, dict) and (
            config is None or (isinstance(config, dict) and _is_disabled(config.get("enabled")))
        ):
            return

        parts = _fqn_parts(raw.get("fullyQualifiedName"))
        name = _entity_name(raw.get("name")) or (parts[0] if len(parts) == 1 else None)
        if filter_names and name and name not in filter_names:
            return
        identity = parts if len(parts) == 1 else (name,) if name else ()
        self._warn_skipped("classification", raw, identity)

    def _tag_skipped(self, classification_name: str, row: object, _exc: Exception) -> None:
        raw = row if isinstance(row, dict) else {}
        if isinstance(row, dict) and _is_disabled(raw.get("autoClassificationEnabled")):
            return

        parts = _fqn_parts(raw.get("fullyQualifiedName"))
        parent_name = _entity_name(classification_name)
        if len(parts) > 1:
            if parent_name and parts[0] != parent_name:
                return
        else:
            name = _entity_name(raw.get("name"))
            parts = (parent_name, name) if parent_name and name else ()
        self._warn_skipped("tag", raw, parts)

    def get_enabled_classifications(self, filter_names: list[str] | None = None) -> list[Classification]:
        """
        Fetch classifications that have auto-classification enabled.

        Args:
            filter_names: Optional list of classification names to include.
                         If provided, only these classifications will be considered.

        Returns:
            List of enabled classification configs
        """
        cache_key = ",".join(sorted(filter_names)) if filter_names else "all"

        cached_classifications = self._classification_cache[cache_key]

        if cached_classifications:
            logger.debug(f"Returning cached enabled classifications for filter: {cache_key}")
            return cached_classifications

        logger.debug("Fetching enabled classifications from OpenMetadata")

        try:
            classifications = list(
                self.metadata.list_all_entities(
                    entity=Classification,
                    skip_on_failure=True,
                    on_skip=partial(self._classification_skipped, filter_names),
                    log_skipped_entities=False,
                    fields=[
                        "name",
                        "autoClassificationConfig",
                        "mutuallyExclusive",
                    ],
                )
            )
        except Exception as exc:
            logger.error(f"Failed to fetch classifications: {exc}")
            return []

        for classification in classifications:
            if filter_names and classification.name.root not in filter_names:
                logger.debug(f"Skipping classification {classification.name.root} (not in filter)")
                continue

            auto_config = classification.autoClassificationConfig
            if not auto_config or not auto_config.enabled:
                logger.debug(f"Skipping classification {classification.name.root} (auto-classification disabled)")
                continue

            cached_classifications.append(classification)

        logger.info(
            f"Found {len(cached_classifications)} enabled classifications: {[c.name.root for c in cached_classifications]}"
        )
        return cached_classifications

    def get_enabled_tags(self, classifications: list[Classification]) -> list[Tag]:
        """
        Get all tags with recognizers from enabled classifications.

        Filters out:
        - Tags where autoClassificationEnabled = False
        - Tags without recognizers

        Args:
            classifications: List of enabled classification configs

        Returns:
            List of tags ready for auto-classification
        """
        classification_names = [c.name.root for c in classifications]

        cache_key = ",".join(sorted(classification_names))
        if cache_key in self._tags_cache:
            logger.debug(f"Returning cached tags for classifications: {cache_key}")
            return self._tags_cache[cache_key]

        logger.info(f"Fetching enabled tags from classifications: {classification_names}")

        candidate_tags: list[Tag] = []

        for classification_name in classification_names:
            try:
                tags = list(
                    self.metadata.list_all_entities(
                        entity=Tag,
                        skip_on_failure=True,
                        on_skip=partial(self._tag_skipped, classification_name),
                        log_skipped_entities=False,
                        fields=[
                            "name",
                            "fullyQualifiedName",
                            "recognizers",
                            "autoClassificationEnabled",
                            "autoClassificationPriority",
                            "classification",
                        ],
                        params={
                            "parent": classification_name,
                        },
                    )
                )

                for tag in tags:
                    if not tag.autoClassificationEnabled:
                        logger.debug(f"Skipping tag {tag.fullyQualifiedName} (auto-classification disabled)")
                        continue

                    if not tag.recognizers:
                        logger.debug(f"Skipping tag {tag.fullyQualifiedName} (no recognizers configured)")
                        continue

                    candidate_tags.append(tag)

            except Exception as exc:
                logger.error(f"Failed to fetch tags for classification {classification_name}: {exc}")
                continue

        logger.info(
            f"Found {len(candidate_tags)} enabled tags with recognizers: "
            + f"{[t.fullyQualifiedName for t in candidate_tags]}"
        )

        self._tags_cache[cache_key] = candidate_tags
        return candidate_tags

    def clear_cache(self) -> None:
        """Clear cached classifications, tags and skip diagnostics."""
        logger.debug("Clearing classification and tag caches")
        self._classification_cache.clear()
        self._tags_cache.clear()
        self._skip_history.clear()
