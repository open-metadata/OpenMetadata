# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""Snowflake semantic views: catalog rows, metric naming, and lineage resolution.

A semantic view declares logical objects — dimensions, facts, metrics — over
one or more base tables, exposed through the Enterprise-only
``INFORMATION_SCHEMA.SEMANTIC_*`` catalog views. This module owns the
behavior shared by the three consumers:

- metadata discovery (``connectors/snowflake.py``): semantic views as
  ``SemanticView`` tables, dimensions/facts as columns, metrics as
  ``Metric`` entities;
- lineage (``lineage/snowflake_semantic_lineage.py``): base table -> view
  edges with column lineage, and view -> metric edges.

Behavior follows the pin (``a3012259ca``,
``snowflake/semantic_view_metrics.py``, ``snowflake/semantic_view_lineage.py``,
``database/semantic_metrics.py``, ``utils/metric_naming.py``,
``snowflake/utils.py`` merge/build helpers): row layout, name hashing,
metric-type inference, first-wins column dedupe, and intra-view reference
resolution. No pin code is copied.
"""

from __future__ import annotations

import hashlib
import re
from dataclasses import dataclass

from smartmetadata_ingestion.records import EntityRef, MetricRecord

# The three INFORMATION_SCHEMA catalog views backing a semantic view.
SEMANTIC_DIMENSIONS = "semantic_dimensions"
SEMANTIC_FACTS = "semantic_facts"
SEMANTIC_METRICS = "semantic_metrics"
SEMANTIC_CATALOG_VIEWS = (SEMANTIC_DIMENSIONS, SEMANTIC_FACTS, SEMANTIC_METRICS)

# Which catalog views become columns on the semantic view Table, and the
# kind label used to deduplicate a name that appears as both a dimension
# and a fact. Metrics are excluded: they are Metric entities, not columns.
SEMANTIC_VIEW_COLUMN_KINDS = (
    ("Dimension", SEMANTIC_DIMENSIONS),
    ("Fact", SEMANTIC_FACTS),
)
# Catalog views whose expressions resolve to base-table columns for lineage.
SEMANTIC_COLUMN_CATALOG_VIEWS = (SEMANTIC_DIMENSIONS, SEMANTIC_FACTS)


@dataclass(frozen=True, slots=True)
class SemanticObjectRow:
    """One row of an INFORMATION_SCHEMA.SEMANTIC_* catalog view.

    Layout matches the pin queries: ``(TABLE_NAME, NAME, DATA_TYPE,
    EXPRESSION, COMMENT, SYNONYMS)``. ``table_name`` is the logical table
    the object is declared on — part of the object's identity, since
    Snowflake scopes names to the logical table.
    """

    table_name: str
    name: str
    data_type: str | None = None
    expression: str | None = None
    comment: str | None = None
    synonyms: str | None = None


# ---------------------------------------------------------------------------
# Metric naming
# ---------------------------------------------------------------------------

# A metric name is prefixed with its service so the global Metric namespace
# stays browsable by service; the digest after it carries the identity. Cap
# the prefix so a long service name cannot push the name past the
# 256-character entityName limit.
SERVICE_PREFIX_MAX_LEN = 64
_FALLBACK_SERVICE_PREFIX = "snowflake"
# NUL separates identity components: no source system permits it in an
# identifier, so part boundaries stay unambiguous.
_IDENTITY_SEPARATOR = "\x00"


def unquote_name_part(part: str) -> str:
    """Normalize one identifier before hashing its canonical identity.

    A double-quoted identifier represents an embedded quote as ``""``;
    decode that wrapper representation without removing quotes that
    belong to the identifier itself.
    """
    value = part or ""
    if len(value) >= 2 and value.startswith('"') and value.endswith('"'):
        return value[1:-1].replace('""', '"')
    return value


def service_prefix(service: str, fallback: str = _FALLBACK_SERVICE_PREFIX) -> str:
    """FQN-safe prefix derived from the service name.

    A service name may carry ``.``, spaces, or ``::``, any of which would
    stop the metric name from being a single FQN segment. Map everything
    outside ``[alnum]``/``_``/``-`` to ``-``. Deliberately lossy: the digest
    is what makes the name unique, so two services that flatten to the
    same prefix still produce different names.
    """
    safe = "".join(
        char if char.isalnum() or char in "_-" else "-" for char in service or ""
    )
    return safe[:SERVICE_PREFIX_MAX_LEN].strip("-") or fallback


def build_metric_name(
    service: str,
    database: str,
    schema: str,
    view: str,
    table: str,
    metric: str,
) -> str:
    """Stable ``<service>-<digest>`` name for a Snowflake semantic-view metric.

    ``table`` is the *logical* table the metric is declared on: one view
    may define both ``orders.total`` and ``returns.total``, so the logical
    table is part of the metric's identity. Every part is unquoted first
    so quoted and raw catalog values hash to the same name.
    """
    parts = tuple(
        unquote_name_part(part)
        for part in (service, database, schema, view, table, metric)
    )
    digest = hashlib.sha256(
        _IDENTITY_SEPARATOR.join(parts).encode("utf-8")
    ).hexdigest()
    return f"{service_prefix(service)}-{digest}"


# ---------------------------------------------------------------------------
# Metric type inference and descriptions
# ---------------------------------------------------------------------------

_METRIC_TYPE_BY_HEAD = {
    "SUM": "SUM",
    "COUNT": "COUNT",
    "COUNT_IF": "COUNT",
    "APPROX_COUNT_DISTINCT": "COUNT",
    "AVG": "AVERAGE",
    "MEAN": "AVERAGE",
    "MIN": "MIN",
    "MAX": "MAX",
    "MEDIAN": "MEDIAN",
    "MODE": "MODE",
    "STDDEV": "STANDARD_DEVIATION",
    "STDDEV_POP": "STANDARD_DEVIATION",
    "STDDEV_SAMP": "STANDARD_DEVIATION",
    "VARIANCE": "VARIANCE",
    "VAR_POP": "VARIANCE",
    "VAR_SAMP": "VARIANCE",
}

# Substrings that make a dimension's declared type a TIME dimension.
# Matched as substrings so they cover the warehouses' spellings at once.
TIME_TYPE_MARKERS = ("DATE", "TIME", "TIMESTAMP")


def _aggregation_head(expression: str | None) -> str | None:
    """The function name an expression opens with, e.g. ``SUM`` for ``SUM(x)``."""
    if not expression:
        return None
    return expression.strip().split("(")[0].strip().upper() or None


def infer_metric_type(expression: str | None) -> str:
    """The MetricType implied by a measure expression's leading aggregation."""
    head = _aggregation_head(expression)
    if head is None:
        return "OTHER"
    return _METRIC_TYPE_BY_HEAD.get(head, "OTHER")


def aggregation_name(expression: str | None) -> str | None:
    """The aggregation function's name, when it is one the server models.

    Gated on ``infer_metric_type`` rather than returning any leading
    token, so a composed measure (``MEASURE(a) / MEASURE(b)``) does not
    report ``MEASURE`` as its aggregation.
    """
    if infer_metric_type(expression) == "OTHER":
        return None
    return _aggregation_head(expression)


def dimension_type(data_type: str | None) -> str | None:
    """Classify a dimension as TIME or CATEGORICAL from its declared type.

    ``None`` when the source did not give a type — an unknown dimension
    carries no type rather than a guessed one.
    """
    if not data_type:
        return None
    upper = data_type.upper()
    return "TIME" if any(marker in upper for marker in TIME_TYPE_MARKERS) else "CATEGORICAL"


def describe(comment: str | None, synonyms: str | None) -> str | None:
    """A dimension/measure description: the source ``COMMENT`` plus synonyms.

    Synonyms are agent/search metadata with no field of their own on a
    metric dimension/measure, so they ride in the description or are lost.
    """
    parts = []
    if comment:
        parts.append(str(comment))
    if synonyms:
        parts.append(f"Synonyms: {synonyms}.")
    return " ".join(parts) or None


# ---------------------------------------------------------------------------
# Semantic view columns
# ---------------------------------------------------------------------------

def merge_semantic_view_column(
    merged: dict[str, SemanticObjectRow], row: SemanticObjectRow
) -> None:
    """Accumulate a dimension/fact row under its column name.

    First wins: the merge deduplicates names that appear in both the
    dimension and the fact catalog. The kind is not carried by the
    column — the semantic detail lives on the Metric entity.
    """
    if row.name not in merged:
        merged[row.name] = row


# ---------------------------------------------------------------------------
# Metric entities
# ---------------------------------------------------------------------------

def _child_name(row: SemanticObjectRow) -> str:
    """``<logical table>.<name>`` for a Metric's dimension/measure children.

    The logical table is part of a semantic object's identity, and the
    server FQNs these children as ``<metric name>.dimension.<name>``.
    Without the qualifier a colliding pair produced two children sharing
    one FQN.
    """
    return ".".join(
        unquote_name_part(part) for part in (row.table_name, row.name)
    )


def build_metric_record(
    *,
    service: str,
    database: str,
    schema: str,
    view: str,
    view_fqn: str,
    metric_row: SemanticObjectRow,
    dimension_rows: list[SemanticObjectRow],
    fact_rows: list[SemanticObjectRow],
) -> MetricRecord:
    """Assemble a MetricRecord for a single Snowflake metric row."""
    return MetricRecord(
        name=build_metric_name(
            service, database, schema, view, metric_row.table_name, metric_row.name
        ),
        display_name=metric_row.name,
        description=metric_row.comment or None,
        metric_type=infer_metric_type(metric_row.expression),
        metric_expression=(
            {"language": "SQL", "code": metric_row.expression}
            if metric_row.expression
            else None
        ),
        dimensions=[
            {
                "name": _child_name(row),
                "type": dimension_type(row.data_type),
                "description": describe(row.comment, row.synonyms),
                "expression": row.expression or None,
            }
            for row in dimension_rows
        ],
        measures=[
            {
                "name": _child_name(row),
                "aggregation": aggregation_name(row.expression),
                "description": describe(row.comment, row.synonyms),
                "expression": row.expression or None,
            }
            for row in fact_rows
        ],
        assets=[EntityRef(type="table", fully_qualified_name=view_fqn)],
    )


# ---------------------------------------------------------------------------
# Lineage resolution primitives
# ---------------------------------------------------------------------------

# A base table identified by (catalog, schema, table).
BaseTable = tuple[str, str, str]
# A semantic view identified within a database by (schema, view).
ViewKey = tuple[str, str]
# A semantic object's identity within one view: (logical_table, name).
# The name alone is not unique — Snowflake declares every object as
# ``<table_alias>.<name>``.
SemanticKey = tuple[str, str]

# A single identifier segment: a double-quoted name or a bare name.
_IDENTIFIER = r'"[^"]*"|[A-Za-z_][\w$]*'
# A dotted chain of two or more identifier segments.
_COLUMN_REF_RE = re.compile(rf"(?:{_IDENTIFIER})(?:\.(?:{_IDENTIFIER}))+")
_SEGMENT_RE = re.compile(_IDENTIFIER)
_MAX_RESOLUTION_DEPTH = 5


def _unquote_identifier(identifier: str) -> str:
    """Strip surrounding double quotes from a Snowflake identifier segment."""
    if len(identifier) >= 2 and identifier[0] == '"' and identifier[-1] == '"':
        return identifier[1:-1]
    return identifier


def extract_column_refs(expression: str | None) -> list[tuple[str, str]]:
    """Extract ``(table, column)`` references from a semantic expression.

    Handles bare, double-quoted, and multi-part qualified identifiers,
    always taking the last two segments of each dotted chain as
    ``(table, column)``.
    """
    refs = []
    for chain in _COLUMN_REF_RE.findall(expression or ""):
        segments = _SEGMENT_RE.findall(chain)
        if len(segments) >= 2:
            refs.append(
                (_unquote_identifier(segments[-2]), _unquote_identifier(segments[-1]))
            )
    return refs


def match_semantic_name(
    table_ref: str,
    name_ref: str,
    columns: dict[SemanticKey, dict],
) -> SemanticKey | None:
    """The ``(logical_table, name)`` key matching a table-qualified reference.

    Matching on the name alone would jump to a same-named object on a
    *different* logical table, which Snowflake allows: names are scoped
    to the logical table.
    """
    lowered = (table_ref.lower(), name_ref.lower())
    for key in columns:
        if (key[0].lower(), key[1].lower()) == lowered:
            return key
    return None


def lookup_base_table(
    table_ref: str, table_map: dict[str, BaseTable]
) -> BaseTable | None:
    """Resolve a logical table alias to its physical base table."""
    lowered = table_ref.lower()
    for logical_name, base_table in table_map.items():
        if logical_name.lower() == lowered:
            return base_table
    return None


def resolve_base_columns(
    column_key: SemanticKey,
    columns: dict[SemanticKey, dict],
    table_map: dict[str, BaseTable],
    depth: int = 0,
) -> list[tuple[BaseTable, str]]:
    """Resolve a semantic object to the physical base-table columns it derives from.

    Follows intra-view references (metric -> fact -> physical column) up
    to ``_MAX_RESOLUTION_DEPTH`` levels to avoid runaway recursion on
    cyclic definitions. Returns a de-duplicated list of
    ``(base_table, base_column)``.
    """
    results: list[tuple[BaseTable, str]] = []
    info = columns.get(column_key)
    if info is not None and depth <= _MAX_RESOLUTION_DEPTH:
        for table_ref, column_ref in extract_column_refs(info.get("expression")):
            matched = match_semantic_name(table_ref, column_ref, columns)
            if matched is not None and matched != column_key:
                for item in resolve_base_columns(matched, columns, table_map, depth + 1):
                    if item not in results:
                        results.append(item)
            else:
                base_table = lookup_base_table(table_ref, table_map)
                if base_table is not None and (base_table, column_ref) not in results:
                    results.append((base_table, column_ref))
    return results
