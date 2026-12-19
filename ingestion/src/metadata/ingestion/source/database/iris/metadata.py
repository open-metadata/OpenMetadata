#  Copyright 2025 OpenMetadata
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
Iris source module
"""

import threading
from collections.abc import Iterable
from contextlib import contextmanager
from typing import Any

from sqlalchemy import text
from sqlalchemy import types as sqltypes
from sqlalchemy.exc import SQLAlchemyError

from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.table import Column, Table, TableType
from metadata.generated.schema.entity.services.connections.database.irisConnection import (
    IrisConnection,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.common_db_source import (
    CommonDbSourceService,
    TableNameAndType,
)
from metadata.ingestion.source.database.iris.queries import (
    IRIS_COLUMN_TYPES,
    IRIS_READ_PROBE,
    IRIS_UNIQUE_CONSTRAINTS,
    IRIS_VECTOR_COLUMNS,
)
from metadata.ingestion.source.database.iris.types import (
    ColumnFacts,
    UnknownTypes,
    parse_vector_parameters,
    resolve,
    resolve_vector,
    unknown_type_message,
    vector_element_message,
    vector_grant_message,
    vector_params_message,
)
from metadata.utils import fqn as fqn_utils

# The per-run sets that keep one warning per problem object stop growing at this many keys.
REPORT_CAP = 1000


def first_report(seen: set, key) -> bool:
    """
    Whether a warning for `key` is to be recorded now. Keys are remembered up to REPORT_CAP; past it a key is not
    stored, so a repeat may be reported again, but no warning is lost and the set stays bounded.
    """
    if key in seen:
        return False
    if len(seen) < REPORT_CAP:
        seen.add(key)
    return True


def apply_default_schema_filter(source) -> None:
    """
    The framework filters with the pipeline's schemaFilterPattern only. When the pipeline has none, use the
    connection's default (irisConnection.json); a pipeline pattern replaces it completely, never merged.
    See ADR:2026-12-17-the-iris-default-schema-filter-yields-to-the-pipelines-schema-filter.
    """
    pattern = source.source_config.schemaFilterPattern
    if pattern is None or not (pattern.includes or pattern.excludes):
        source.source_config.schemaFilterPattern = source.service_connection.schemaFilterPattern


class IrisSource(CommonDbSourceService):
    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        service_connection = config.serviceConnection
        connection = service_connection.root.config if service_connection is not None else None
        if not isinstance(connection, IrisConnection):
            raise InvalidSourceException(f"Expected IrisConnection, but got {connection}")
        source = cls(config, metadata)
        apply_default_schema_filter(source)
        return source

    def get_database_names(self) -> Iterable[str]:
        # One service connects to one Namespace, which is the Database
        # (ADR:2026-12-17-one-iris-service-is-one-namespace-and-the-namespace-is-the-database).
        # Do not call set_inspector(): it writes service_connection.database, which this model lacks.
        yield self.service_connection.namespace

    # --- 002: catalog ---

    @contextmanager
    def report_access_gap(self, fqn: str, feature: str, schema: str, name: str | None = None):
        """
        Record one IRIS-ACCESS status warning
        (ADR:2026-12-17-iris-access-gaps-and-unsupported-features-are-warnings-never-failures) for a failed read of one
        object feature, then go on.
        A schema-level read passes no name, and the message names the schema alone.
        """
        try:
            yield
        except SQLAlchemyError as exc:
            reason = str(getattr(exc, "orig", None) or exc).strip()
            first_line = reason.splitlines()[0] if reason else type(exc).__name__
            where = schema if name is None else f"{schema}.{name}"
            # Once per object and feature: keys are read in three steps but count as one feature.
            reported = vars(self).setdefault("_access_gaps_reported", set())
            if first_report(reported, (fqn, feature)):
                self.status.warning(fqn, f"IRIS-ACCESS: cannot read {feature} of {where}: {first_line}")

    def _fqn(self, entity_type: type, **names) -> str:
        """The FQN of an entity of the current service and Namespace; `names` are the remaining parts."""
        context = self.context.get()
        fqn = fqn_utils.build(
            metadata=self.metadata,
            entity_type=entity_type,
            service_name=getattr(context, "database_service"),  # noqa: B009  TopologyContext fields are dynamic
            database_name=getattr(context, "database"),  # noqa: B009
            **names,
        )
        if fqn is None:
            raise ValueError(f"Cannot build the FQN of {entity_type.__name__} {names}")
        return fqn

    def _table_fqn(self, schema_name: str, table_name: str) -> str:
        return self._fqn(Table, schema_name=schema_name, table_name=table_name, skip_es_search=True)

    # The base is a static method returning str; this one needs self and may return None.
    def get_table_description(self, schema_name: str, table_name: str, inspector) -> str | None:  # type: ignore[override]
        with self.report_access_gap(self._table_fqn(schema_name, table_name), "description", schema_name, table_name):
            return inspector.get_table_comment(table_name, schema_name).get("text")
        return None

    def get_schema_definition(self, table_type, table_name: str, schema_name: str, inspector) -> str | None:
        if table_type != TableType.View:
            return None
        with self.report_access_gap(
            self._table_fqn(schema_name, table_name), "view definition", schema_name, table_name
        ):
            definition = inspector.get_view_definition(table_name, schema_name)
            return str(definition).strip() if definition is not None else None
        return None

    # The base is a static method; this one needs self to report access gaps.
    def _get_columns_with_constraints(self, schema_name: str, table_name: str, inspector):  # type: ignore[override]
        # Keys: PK, unique and foreign keys are read one by one so one unreadable kind does not hide the others.
        table_fqn = self._table_fqn(schema_name, table_name)
        pk_columns, unique_columns, foreign_columns = [], [], []
        with self.report_access_gap(table_fqn, "keys", schema_name, table_name):
            pk_columns = inspector.get_pk_constraint(table_name, schema_name).get("constrained_columns") or []
        with self.report_access_gap(table_fqn, "keys", schema_name, table_name):
            by_constraint: dict[str, list[str]] = {}
            for constraint_name, column_name in self.connection.execute(
                text(IRIS_UNIQUE_CONSTRAINTS), {"schema": schema_name, "table": table_name}
            ):
                by_constraint.setdefault(constraint_name, []).append(column_name)
            unique_columns = list(by_constraint.values())
        with self.report_access_gap(table_fqn, "keys", schema_name, table_name):
            foreign_columns = [
                constraint
                for constraint in inspector.get_foreign_keys(table_name, schema_name)
                if constraint.get("constrained_columns")
            ]
        return pk_columns, unique_columns, foreign_columns

    def _get_columns_internal(self, schema_name, table_name, db_name, inspector, table_type=None):
        columns = []
        with self.report_access_gap(self._table_fqn(schema_name, table_name), "columns", schema_name, table_name):
            columns = inspector.get_columns(table_name, schema_name, table_type=table_type, db_name=db_name)
        self.map_column_types(schema_name, table_name, columns)
        self.enrich_vector_columns(schema_name, table_name, columns)
        return columns

    # --- 003: type map ---

    def map_column_types(self, schema_name: str, table_name: str, columns: list[Any]) -> None:
        """
        Resolve each column's type from its own INFORMATION_SCHEMA.COLUMNS row through the one type table, not from
        the dialect's reflected type. Sets `type` and `system_data_type`; the framework builds the column from them.
        An unmapped type is cataloged as UNKNOWN with one IRIS-UNKNOWN-TYPE warning per type per run.
        See ADR:2026-12-17-iris-column-types-come-from-one-table-and-vector-is-optional-enrichment.
        """
        if not columns:
            return
        facts: dict[str, ColumnFacts] = {}
        with self.report_access_gap(self._table_fqn(schema_name, table_name), "columns", schema_name, table_name):
            rows = self.connection.execute(text(IRIS_COLUMN_TYPES), {"schema": schema_name, "table": table_name})
            # The catalog may compare names case-insensitively; keep the exact (schema, table) only (Principle III).
            facts = {row[2]: ColumnFacts(*row[3:7]) for row in rows if (row[0], row[1]) == (schema_name, table_name)}
        unknown = vars(self).setdefault("_unknown_types", UnknownTypes())
        for column in columns:
            column_facts = facts.get(column["name"])
            if column_facts is None:
                continue
            resolved = resolve(column_facts)
            column["type"] = resolved.sqlalchemy_type
            column["system_data_type"] = resolved.display
            where = f"{schema_name}.{table_name}.{column['name']}"
            if not resolved.known and unknown.first(column_facts.data_type or "", where):
                self.status.warning(self._database_fqn(), unknown_type_message(column_facts.data_type or "", where))

    def _database_fqn(self) -> str:
        return self._fqn(Database)

    # --- 004: dictionary / VECTOR enrichment ---

    def enrich_vector_columns(self, schema_name: str, table_name: str, columns: list[Any]) -> None:
        """
        ADR:2026-12-17-iris-column-types-come-from-one-table-and-vector-is-optional-enrichment: the SQL catalog reports
        VECTOR as varchar, so it is cataloged as VARCHAR. Replace `type` and
        `system_data_type` of the columns the class dictionary names as %Library.Vector with ARRAY of the element type
        and VECTOR(<TYPE>, <dim>), or VECTOR(<TYPE>) for a VECTOR without a length. Only varchar columns can be
        VECTOR; a table without one reads nothing.
        """
        candidates = [column for column in columns if isinstance(column.get("type"), sqltypes.VARCHAR)]
        if not candidates:
            return
        vectors = self._vector_columns()
        warned = vars(self).setdefault("_vector_params_reported", set())
        for column in candidates:
            parameters = vectors.get((schema_name, table_name, column["name"]))
            if parameters is None:
                continue
            column_fqn = self._fqn(Column, schema_name=schema_name, table_name=table_name, column_name=column["name"])
            facts = parse_vector_parameters(parameters)
            if facts is None:
                if first_report(warned, column_fqn):
                    self.status.warning(column_fqn, vector_params_message(parameters))
                continue
            resolved = resolve_vector(facts)
            column["type"] = resolved.sqlalchemy_type
            column["system_data_type"] = resolved.display
            if not resolved.known and first_report(warned, column_fqn):
                self.status.warning(column_fqn, vector_element_message(facts.element))

    def _vector_columns(self) -> dict[tuple[str, str, str], str]:
        """
        The run's VECTOR columns, {(schema, table, column): parameters}, read once from %Dictionary.CompiledProperty.
        Workers that ask while the read runs wait for it, and the cache is published only when it is complete.
        See ADR:2026-12-19-iris-vector-columns-are-read-once-and-published-complete.
        When the read fails (a login without SELECT on it), the run gets one IRIS-VECTOR-GRANT hint with the first line
        of the error, and an empty result. The ADR:2026-12-17-the-iris-dialect-state-is-preset-from-plain-sql-reads
        preset is not consulted: it probes PropertyDefinition, which
        the dialect reads, and a login can hold either grant without the other.
        """
        if "_vector_cache" in self.__dict__:
            return self._vector_cache
        with vars(self).setdefault("_vector_lock", threading.Lock()):
            if "_vector_cache" in self.__dict__:
                return self._vector_cache
            vectors: dict[tuple[str, str, str], str] = {}
            username = self.service_connection.username
            try:
                rows = self.connection.execute(text(IRIS_VECTOR_COLUMNS))
                vectors = {(schema, table, field or name): params for schema, table, field, name, params in rows}
            except SQLAlchemyError as exc:
                reason = str(getattr(exc, "orig", None) or exc).strip()
                first_line = reason.splitlines()[0] if reason else type(exc).__name__
                self.status.warning(self._database_fqn(), vector_grant_message(username, first_line))
            self._vector_cache = vectors
            return vectors

    # --- 005: access gaps ---

    def _schema_fqn(self, schema_name: str) -> str:
        return self._fqn(DatabaseSchema, schema_name=schema_name, skip_es_search=True)

    def query_table_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        # The framework only logs a failed listing: the schema would be cataloged empty with no status entry. The list
        # is built inside the block, so a parent that returns a generator fails here and not after the block ended.
        with self.report_access_gap(self._schema_fqn(schema_name), "tables", schema_name):
            return list(super().query_table_names_and_types(schema_name))
        return []

    def query_view_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        with self.report_access_gap(self._schema_fqn(schema_name), "views", schema_name):
            return list(super().query_view_names_and_types(schema_name))
        return []

    def get_columns_and_constraints(self, schema_name, table_name, db_name, inspector, table_type=None):
        # The framework calls this once per cataloged table and view; the readability check follows its reads.
        result = super().get_columns_and_constraints(schema_name, table_name, db_name, inspector, table_type)
        self.check_readable(schema_name, table_name)
        return result

    def check_readable(self, schema_name: str, table_name: str) -> None:
        """
        A table the login holds only REFERENCES or a column-level SELECT on is listed and its catalog reads succeed,
        so nothing else tells that its rows cannot be read (and that columns may be hidden). One no-row read per
        cataloged table and view; a refusal is one IRIS-ACCESS `data` warning.
        """
        quote = self.connection.dialect.identifier_preparer.quote_identifier
        probe = IRIS_READ_PROBE.format(schema=quote(schema_name), table=quote(table_name))
        with self.report_access_gap(self._table_fqn(schema_name, table_name), "data", schema_name, table_name):
            # exec_driver_sql: a quoted name may hold a colon, which text() would read as a bind parameter.
            self.connection.exec_driver_sql(probe).close()
