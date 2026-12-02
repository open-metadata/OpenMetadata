# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

from __future__ import annotations

from collections.abc import Callable, Iterable
from typing import Any, Protocol

from smartmetadata_ingestion.config import SourceConfig, WorkflowConfig
from smartmetadata_ingestion.connectors.registry import register_source
from smartmetadata_ingestion.errors import WorkflowError
from smartmetadata_ingestion.incremental import INCREMENTAL_ENGINES, ResolvedIncremental
from smartmetadata_ingestion.records import (
    AppRecord,
    ChartRecord,
    ClassificationRecord,
    ColumnLineage,
    ColumnRecord,
    DashboardRecord,
    DashboardServiceRecord,
    DatabaseRecord,
    DatabaseServiceRecord,
    EntityRef,
    LifeCycleAccessRecord,
    LifeCycleRecord,
    LineageEndpoint,
    LineageRecord,
    PipelineRecord,
    PipelineServiceRecord,
    ProfileRecord,
    SchemaRecord,
    StoredProcedureRecord,
    TableConstraintRecord,
    TableRecord,
    TagLabelRecord,
    TagRecord,
    TestCaseResultRecord,
    UsageRecord,
    WorkflowRecord,
)


class Source(Protocol):
    def produce(self) -> Iterable[WorkflowRecord]: ...

    def prepare(self) -> None:
        """Optional setup before produce. Default is a no-op."""

    def close(self) -> None:
        """Optional teardown after produce. Default is a no-op."""


@register_source("static")
class StaticSource:
    """Fixture/source-of-record list used in tests and documented dry runs."""

    def __init__(self, config: SourceConfig):
        self._config = config

    def prepare(self) -> None:
        return None

    def close(self) -> None:
        return None

    def produce(self) -> Iterable[WorkflowRecord]:
        yield DatabaseServiceRecord(
            name=self._config.service_name,
            service_type="CustomDatabase",
            display_name=self._config.service_display_name,
        )
        for raw in self._config.records:
            yield parse_static_record(raw, default_service=self._config.service_name)


def _tag_labels(raw: Any) -> list[TagLabelRecord]:
    labels: list[TagLabelRecord] = []
    for entry in raw or []:
        if isinstance(entry, dict):
            labels.append(
                TagLabelRecord(
                    tag_fqn=entry["tagFqn"] if "tagFqn" in entry else entry["tag_fqn"],
                    source=entry["source"],
                    label_type=entry.get("labelType") or entry.get("label_type"),
                    state=entry["state"],
                )
            )
    return labels


def _life_cycle(raw: Any) -> LifeCycleRecord | None:
    if not isinstance(raw, dict):
        return None
    parts: dict[str, LifeCycleAccessRecord] = {}
    for key in ("created", "updated", "accessed"):
        detail = raw.get(key)
        if isinstance(detail, dict) and detail.get("timestamp") is not None:
            parts[key] = LifeCycleAccessRecord(
                timestamp=int(detail["timestamp"]),
                accessed_by_a_process=detail.get("accessedByAProcess")
                or detail.get("accessed_by_a_process"),
            )
    return LifeCycleRecord(**parts) if parts else None


def _table_constraints(raw: Any) -> list[TableConstraintRecord]:
    constraints: list[TableConstraintRecord] = []
    for entry in raw or []:
        if isinstance(entry, dict):
            constraints.append(
                TableConstraintRecord(
                    constraint_type=entry.get("constraintType")
                    or entry["constraint_type"],
                    columns=list(entry.get("columns") or []),
                    referred_columns=entry.get("referredColumns")
                    or entry.get("referred_columns"),
                    relationship_type=entry.get("relationshipType")
                    or entry.get("relationship_type"),
                )
            )
    return constraints


def _owner_names(raw: Any) -> list[str]:
    names: list[str] = []
    for entry in raw or []:
        if isinstance(entry, str):
            names.append(entry)
        elif isinstance(entry, dict) and entry.get("name"):
            names.append(str(entry["name"]))
    return names


def parse_static_record(raw: dict, *, default_service: str) -> WorkflowRecord:
    kind = raw.get("kind")
    if kind == "database":
        return DatabaseRecord(
            name=raw["name"],
            service=raw.get("service", default_service),
            description=raw.get("description"),
        )
    if kind == "schema":
        return SchemaRecord(
            name=raw["name"],
            database=raw["database"],
            description=raw.get("description"),
        )
    if kind == "table":
        columns = [
            ColumnRecord(
                name=column["name"],
                data_type=column.get("dataType", column.get("data_type", "STRING")),
                data_type_display=column.get("dataTypeDisplay"),
                description=column.get("description"),
                ordinal_position=column.get("ordinalPosition"),
                constraint=column.get("constraint"),
                tags=_tag_labels(column.get("tags")),
            )
            for column in raw.get("columns", [])
        ]
        return TableRecord(
            name=raw["name"],
            database_schema=raw["databaseSchema"],
            columns=columns,
            table_type=raw.get("tableType", "Regular"),
            description=raw.get("description"),
            tags=_tag_labels(raw.get("tags")),
            owner_names=_owner_names(
                raw.get("ownerNames", raw.get("owners"))
            ),
            schema_definition=raw.get("schemaDefinition")
            or raw.get("schema_definition"),
            table_constraints=_table_constraints(
                raw.get("tableConstraints", raw.get("table_constraints"))
            ),
            life_cycle=_life_cycle(raw.get("lifeCycle", raw.get("life_cycle"))),
            extension=raw.get("extension"),
        )
    if kind in {"storedProcedure", "stored_procedure"}:
        code_block = raw.get("storedProcedureCode")
        code = raw.get("code", "")
        if isinstance(code_block, dict) and code_block.get("code") is not None:
            code = code_block["code"]
        language = raw.get("language", "SQL")
        if isinstance(code_block, dict) and code_block.get("language"):
            language = code_block["language"]
        return StoredProcedureRecord(
            name=raw["name"],
            database_schema=raw["databaseSchema"],
            stored_procedure_type=raw.get(
                "storedProcedureType", raw.get("stored_procedure_type", "StoredProcedure")
            ),
            language=language,
            code=code,
            description=raw.get("description"),
            tags=_tag_labels(raw.get("tags")),
            owner_names=_owner_names(
                raw.get("ownerNames", raw.get("owners"))
            ),
            life_cycle=_life_cycle(raw.get("lifeCycle", raw.get("life_cycle"))),
            extension=raw.get("extension"),
        )
    if kind == "lineage":
        from_entity = raw["fromEntity"]
        to_entity = raw["toEntity"]
        columns_lineage = [
            ColumnLineage(
                from_columns=list(col.get("fromColumns") or col.get("from_columns") or []),
                to_column=col.get("toColumn") or col["to_column"],
                function=col.get("function"),
            )
            for col in raw.get("columnsLineage") or raw.get("columns_lineage") or []
        ]
        pipeline = None
        raw_pipeline = raw.get("pipeline")
        if isinstance(raw_pipeline, dict):
            pipeline = EntityRef(
                type=raw_pipeline["type"],
                fully_qualified_name=raw_pipeline.get("fullyQualifiedName")
                or raw_pipeline.get("fully_qualified_name"),
                id=raw_pipeline.get("id"),
                name=raw_pipeline.get("name"),
            )
        return LineageRecord(
            from_entity=LineageEndpoint(type=from_entity["type"], fqn=from_entity["fqn"]),
            to_entity=LineageEndpoint(type=to_entity["type"], fqn=to_entity["fqn"]),
            description=raw.get("description"),
            source=raw.get("source", "Manual"),
            sql_query=raw.get("sqlQuery"),
            columns_lineage=columns_lineage,
            pipeline=pipeline,
        )
    if kind == "usage":
        return UsageRecord(
            entity_type=raw.get("entityType") or raw.get("entity_type") or "table",
            fqn=raw["fqn"],
            date=raw["date"],
            count=int(raw["count"]),
        )
    if kind == "profile":
        return ProfileRecord(
            entity_type=raw.get("entityType") or raw.get("entity_type") or "table",
            fqn=raw.get("fqn"),
            table_id=raw.get("tableId") or raw.get("table_id"),
            profile_data=raw.get("profileData") or raw.get("profile_data"),
            profile_type=raw.get("profileType") or raw.get("profile_type"),
            timestamp=raw.get("timestamp"),
            table_profile=raw.get("tableProfile") or raw.get("table_profile"),
            column_profile=list(raw.get("columnProfile") or raw.get("column_profile") or []),
            system_profile=list(raw.get("systemProfile") or raw.get("system_profile") or []),
        )
    if kind in {"testCaseResult", "test_case_result"}:
        return TestCaseResultRecord(
            test_case_fqn=raw.get("testCaseFqn") or raw.get("test_case_fqn") or raw["fqn"],
            timestamp=int(raw["timestamp"]),
            test_case_status=raw.get("testCaseStatus") or raw["test_case_status"],
            test_result_value=list(
                raw.get("testResultValue") or raw.get("test_result_value") or []
            ),
            result=raw.get("result"),
            sample_data=raw.get("sampleData") or raw.get("sample_data"),
            passed_rows=raw.get("passedRows", raw.get("passed_rows")),
            failed_rows=raw.get("failedRows", raw.get("failed_rows")),
            passed_rows_percentage=raw.get(
                "passedRowsPercentage", raw.get("passed_rows_percentage")
            ),
            failed_rows_percentage=raw.get(
                "failedRowsPercentage", raw.get("failed_rows_percentage")
            ),
            duration=raw.get("duration"),
        )
    if kind == "classification":
        return ClassificationRecord(
            name=raw["name"],
            description=raw["description"],
            display_name=raw.get("displayName") or raw.get("display_name"),
            provider=raw.get("provider"),
            mutually_exclusive=raw.get(
                "mutuallyExclusive", raw.get("mutually_exclusive")
            ),
        )
    if kind == "tag":
        return TagRecord(
            name=raw["name"],
            description=raw["description"],
            classification=raw.get("classification"),
            parent=raw.get("parent"),
            display_name=raw.get("displayName") or raw.get("display_name"),
            provider=raw.get("provider"),
            mutually_exclusive=raw.get(
                "mutuallyExclusive", raw.get("mutually_exclusive")
            ),
        )
    if kind == "app":
        return AppRecord(
            name=raw["name"],
            display_name=raw.get("displayName") or raw.get("display_name"),
            description=raw.get("description"),
            bot=raw.get("bot"),
            app_configuration=raw.get("appConfiguration")
            or raw.get("app_configuration"),
            app_schedule=raw.get("appSchedule") or raw.get("app_schedule"),
            supports_interrupt=raw.get(
                "supportsInterrupt", raw.get("supports_interrupt")
            ),
            allow_bot_impersonation=raw.get(
                "allowBotImpersonation", raw.get("allow_bot_impersonation")
            ),
        )
    if kind == "databaseService":
        return DatabaseServiceRecord(
            name=raw["name"],
            service_type=raw.get("serviceType", raw.get("service_type")),
            description=raw.get("description"),
            display_name=raw.get("displayName") or raw.get("display_name"),
            connection=raw.get("connection"),
        )
    if kind == "pipelineService":
        return PipelineServiceRecord(
            name=raw["name"],
            service_type=raw.get("serviceType", raw.get("service_type")),
            description=raw.get("description"),
            display_name=raw.get("displayName") or raw.get("display_name"),
            connection=raw.get("connection"),
        )
    if kind == "pipeline":
        return PipelineRecord(
            name=raw["name"],
            service=raw["service"],
            display_name=raw.get("displayName") or raw.get("display_name"),
            description=raw.get("description"),
            source_url=raw.get("sourceUrl") or raw.get("source_url"),
            concurrency=raw.get("concurrency"),
            pipeline_location=raw.get("pipelineLocation") or raw.get("pipeline_location"),
            schedule_interval=raw.get("scheduleInterval") or raw.get("schedule_interval"),
            tasks=raw.get("tasks"),
            state=raw.get("state"),
        )
    if kind == "dashboardService":
        return DashboardServiceRecord(
            name=raw["name"],
            service_type=raw.get("serviceType", raw.get("service_type")),
            description=raw.get("description"),
            display_name=raw.get("displayName") or raw.get("display_name"),
            connection=raw.get("connection"),
        )
    if kind == "dashboard":
        return DashboardRecord(
            name=raw["name"],
            service=raw["service"],
            display_name=raw.get("displayName") or raw.get("display_name"),
            description=raw.get("description"),
            source_url=raw.get("sourceUrl") or raw.get("source_url"),
            project=raw.get("project"),
            charts=raw.get("charts"),
        )
    if kind == "chart":
        return ChartRecord(
            name=raw["name"],
            service=raw["service"],
            display_name=raw.get("displayName") or raw.get("display_name"),
            description=raw.get("description"),
            chart_type=raw.get("chartType") or raw.get("chart_type"),
            source_url=raw.get("sourceUrl") or raw.get("source_url"),
        )
    raise WorkflowError(f"unsupported static record kind {kind!r}")


def build_source(
    config: WorkflowConfig,
    source: Source | None = None,
    *,
    profiler_settings_reader: Callable[[], dict[str, Any] | None] | None = None,
    incremental: ResolvedIncremental | None = None,
) -> Source:
    """Build the source for a workflow config.

    ``profiler_settings_reader`` is the server kill-switch reader (the
    workflow's RestClient). It is only passed to messaging sources: they
    are the only ones that sample, and every other factory takes no such
    keyword. A messaging source without a reader fails its sampling gate
    closed (ADR:2026-11-08-sampler-messaging-double-gate-fail-closed).

    ``incremental`` is the resolved incremental window. It is only
    passed to the engines that implement incremental extraction
    (Snowflake, Redshift, UnityCatalog — official incremental scope);
    every other engine ignores it and runs a full extraction.
    """
    if source is not None:
        return source
    from smartmetadata_ingestion.connectors.registry import get_source, load_builtin_sources

    load_builtin_sources()
    if profiler_settings_reader is not None and config.source.type in {"kafka", "redpanda"}:
        return get_source(
            config.source.type,
            config.source,
            profiler_settings_reader=profiler_settings_reader,
        )
    engine = str(config.source.type or "").strip().lower()
    if incremental is not None and engine in INCREMENTAL_ENGINES:
        return get_source(
            config.source.type,
            config.source,
            incremental=incremental,
        )
    return get_source(config.source.type, config.source)
