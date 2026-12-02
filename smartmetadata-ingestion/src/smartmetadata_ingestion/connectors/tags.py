# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Native source-system tag collection for database connectors.

Clean-room port of the pin's tag machinery (pin a3012259ca):
- the three-level gating in ``database_service.py:401,409,417``
  (``yield_table_tag_details`` / ``yield_database_schema_tag_details`` /
  ``yield_database_tag_details``, each gated on ``includeTags`` and
  followed by ``_drain_tag_definitions``),
- ``domain/tags/registry.py`` (``TagRegistry``: definitions deduped by
  tag FQN, labels attached per entity FQN, default label
  Automated/Suggested/Classification),
- ``databricks/tags.py`` (``map_databricks_tag``),
- the per-engine tag sources: Postgres ``pg_policy``
  (``postgres/queries.py:78``), Snowflake account-usage
  ``tag_references`` (``snowflake/queries.py:94,104,117``), Databricks /
  Unity Catalog ``information_schema`` tag tables
  (``databricks/queries.py:69-92``, ``unitycatalog/queries.py:17-31``).

Only engines with a native tag source in the pin get one here. MySQL,
MariaDB, MSSQL, Doris, Greenplum, Redshift and Timescale have no tag
implementation in the pin (``common_db_source.py:505`` leaves
``yield_tag`` empty: "Each source should implement its own when
needed"), so ``includeTags`` is a no-op for them there as well.
"""

from __future__ import annotations

import logging
import re
from collections.abc import Iterable
from dataclasses import dataclass

from smartmetadata_ingestion.records import (
    ClassificationRecord,
    TagLabelRecord,
    TagRecord,
    WorkflowRecord,
)

logger = logging.getLogger(__name__)

# Pin ``fqn.ENTITY_NAME_MAX_LENGTH`` / ``is_valid_entity_name``: a name
# the server accepts is 1..256 characters and holds no '"', '>' or '::'
# and no control characters.
_ENTITY_NAME_MAX_LENGTH = 256
_ENTITY_NAME_PATTERN = re.compile(r'^((?!::)[^>"\x00-\x1f])*$')


def is_valid_entity_name(name: str) -> bool:
    """Whether the server would accept ``name`` as an entity name."""
    return (
        0 < len(name) <= _ENTITY_NAME_MAX_LENGTH
        and _ENTITY_NAME_PATTERN.fullmatch(name) is not None
    )


@dataclass(frozen=True)
class TagDefinition:
    """One source-native tag: a classification plus a tag within it."""

    classification_name: str
    tag_name: str
    classification_description: str
    tag_description: str

    @property
    def fqn(self) -> str:
        return f"{self.classification_name}.{self.tag_name}"


@dataclass(frozen=True)
class TagMappingConfig:
    """Descriptions and fallback classification for native key-value tags."""

    classification_description: str
    tag_description: str
    valueless_classification: str
    valueless_description: str


DATABRICKS_TAG_MAPPING = TagMappingConfig(
    classification_description="DATABRICKS TAG CLASSIFICATION",
    tag_description="DATABRICKS TAG",
    valueless_classification="DATABRICKS_TAGS",
    valueless_description="Databricks tags ingested as key-only (no associated value).",
)

UNITY_CATALOG_TAG_MAPPING = TagMappingConfig(
    classification_description="UNITY CATALOG TAG CLASSIFICATION",
    tag_description="UNITY CATALOG TAG",
    valueless_classification="UNITY_CATALOG_TAGS",
    valueless_description="Unity Catalog tags ingested as key-only (no associated value).",
)


def map_databricks_tag(
    name: str | None, value: str | None, config: TagMappingConfig
) -> TagDefinition | None:
    """Map a native Databricks / Unity Catalog tag to its definition.

    Pin ``databricks/tags.py:28``: a valued tag becomes
    classification=name / tag=value; a valueless tag falls back to the
    shared valueless classification with the name as the tag.
    """
    if not name:
        return None
    if value and str(value).strip():
        return TagDefinition(
            classification_name=name,
            tag_name=str(value),
            classification_description=config.classification_description,
            tag_description=config.tag_description,
        )
    return TagDefinition(
        classification_name=config.valueless_classification,
        tag_name=name,
        classification_description=config.valueless_description,
        tag_description=config.valueless_description,
    )


POSTGRES_CLASSIFICATION_NAME = "PostgresPolicyTags"


def postgres_tag_definition(
    policy_name: str, *, classification_name: str
) -> TagDefinition:
    """A Postgres ``pg_policy`` row as a tag definition.

    Pin ``postgres/metadata.py:229``: the classification is the
    connection's ``classificationName`` and the tag is the policy name.
    """
    return TagDefinition(
        classification_name=classification_name,
        tag_name=policy_name,
        classification_description="Postgres Tag Name",
        tag_description="Postgres Tag Value",
    )


def snowflake_tag_definition(
    tag_name: str, tag_value: str | None
) -> TagDefinition | None:
    """A Snowflake ``tag_references`` row as a tag definition.

    Pin ``snowflake/metadata.py:617``: the classification is the tag
    name and the tag is the tag value. A tag without a value carries no
    meaning and is skipped (pin ``has_tag_value``).
    """
    if not tag_value:
        return None
    return TagDefinition(
        classification_name=tag_name,
        tag_name=tag_value,
        classification_description="SNOWFLAKE TAG NAME",
        tag_description="SNOWFLAKE TAG VALUE",
    )


class TagCollector:
    """Per-run tag definitions plus per-entity labels, pin-shaped.

    Mirrors ``TagRegistry.define`` / ``attach`` / ``drain``: definitions
    are deduped by tag FQN (first description wins), labels attach per
    entity FQN, and a name the server would reject is skipped with a
    warning instead of failing the run (pin ``define_tag``). The one
    deliberate difference from the pin: labels attach in the same run.
    The pin only attaches labels for tags that already exist on the
    server when the table request is built, so a brand-new tag lands on
    the second run; this runner yields the definitions first (the
    workflow writes classifications/tags before tables, and the bulk
    sink flushes them before any buffered table), so the tag exists by
    the time the table carrying its label is written.
    """

    def __init__(self) -> None:
        self._definitions: dict[str, TagDefinition] = {}
        self._labels: dict[str, list[TagLabelRecord]] = {}
        self._seen_labels: set[tuple[str, str]] = set()

    def define(self, definition: TagDefinition | None, *, entity_fqn: str) -> bool:
        """Register a definition and attach its label to ``entity_fqn``.

        Returns False when the definition is missing or unusable and
        nothing was attached.
        """
        if definition is None:
            return False
        if not (
            is_valid_entity_name(definition.classification_name)
            and is_valid_entity_name(definition.tag_name)
        ):
            logger.warning(
                "%s: skipped tag %r in classification %r: classification and "
                "tag names must be 1 to %d characters long and cannot contain "
                "'\"', '>' or '::' or control characters",
                entity_fqn,
                definition.tag_name,
                definition.classification_name,
                _ENTITY_NAME_MAX_LENGTH,
            )
            return False
        self._definitions.setdefault(definition.fqn, definition)
        key = (entity_fqn, definition.fqn)
        if key not in self._seen_labels:
            self._seen_labels.add(key)
            self._labels.setdefault(entity_fqn, []).append(
                TagLabelRecord(
                    tag_fqn=definition.fqn,
                    source="Classification",
                    label_type="Automated",
                    state="Suggested",
                )
            )
        return True

    def labels_for(self, entity_fqn: str) -> list[TagLabelRecord]:
        """Labels attached to ``entity_fqn``, in first-seen order."""
        return list(self._labels.get(entity_fqn, ()))

    def definitions(self) -> Iterable[WorkflowRecord]:
        """Classification and tag create records, classifications first."""
        classifications: dict[str, TagDefinition] = {}
        for definition in self._definitions.values():
            classifications.setdefault(
                definition.classification_name, definition
            )
        for definition in classifications.values():
            yield ClassificationRecord(
                name=definition.classification_name,
                description=definition.classification_description,
            )
        for definition in self._definitions.values():
            yield TagRecord(
                name=definition.tag_name,
                description=definition.tag_description,
                classification=definition.classification_name,
            )
