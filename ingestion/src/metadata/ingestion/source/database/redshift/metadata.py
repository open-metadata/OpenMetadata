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
Redshift source ingestion
"""

import traceback
from collections.abc import Iterable
from typing import TYPE_CHECKING

from sqlalchemy import sql, text
from sqlalchemy.dialects.postgresql.base import PGDialect
from sqlalchemy.engine.reflection import Inspector
from sqlalchemy_redshift.dialect import (
    FOREIGN_KEY_RE,
    SQL_IDENTIFIER_RE,
    RedshiftDialect,
    RedshiftDialectMixin,
)

from metadata.generated.schema.api.data.createStoredProcedure import (
    CreateStoredProcedureRequest,
)
from metadata.generated.schema.entity.data.database import Database
from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
from metadata.generated.schema.entity.data.storedProcedure import (
    Language,
    StoredProcedureCode,
)
from metadata.generated.schema.entity.data.table import (
    ConstraintType,
    Table,
    TableConstraint,
    TableType,
)
from metadata.generated.schema.entity.services.connections.database.redshiftConnection import (
    RedshiftConnection,
)
from metadata.generated.schema.entity.services.ingestionPipelines.status import (
    StackTraceError,
)
from metadata.generated.schema.metadataIngestion.workflow import (
    Source as WorkflowSource,
)
from metadata.generated.schema.type.basic import EntityName
from metadata.ingestion.api.delete import delete_entity_by_name
from metadata.ingestion.api.models import Either
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.progress.modes import TotalsDeclarer
from metadata.ingestion.source.database.common_db_source import (
    CommonDbSourceService,
    TableNameAndType,
)
from metadata.ingestion.source.database.external_table_lineage_mixin import (
    ExternalTableLineageMixin,
)
from metadata.ingestion.source.database.incremental_metadata_extraction import (
    IncrementalConfig,
)
from metadata.ingestion.source.database.life_cycle_query_mixin import (
    LifeCycleQueryMixin,
)
from metadata.ingestion.source.database.multi_db_source import MultiDBSource
from metadata.ingestion.source.database.redshift.datashare import (
    RedshiftDatashareCatalog,
)
from metadata.ingestion.source.database.redshift.incremental_table_processor import (
    RedshiftIncrementalTableProcessor,
)
from metadata.ingestion.source.database.redshift.models import RedshiftStoredProcedure
from metadata.ingestion.source.database.redshift.queries import (
    REDSHIFT_EXTERNAL_TABLE_LOCATION,
    REDSHIFT_GET_ALL_CONSTRAINTS,
    REDSHIFT_GET_ALL_SCHEMAS,
    REDSHIFT_GET_DATABASE_NAMES,
    REDSHIFT_GET_STORED_PROCEDURES,
    REDSHIFT_LIFE_CYCLE_QUERY,
)
from metadata.ingestion.source.database.redshift.strategy import (
    BaseStrategy,
    DatashareStrategy,
    RedshiftMetadataStrategy,
)
from metadata.ingestion.source.database.redshift.utils import (
    _get_all_relation_info,
    _get_column_info,
    _get_pg_column_info,
    _get_schema_column_info,
    _load_domains,
    _redshift_initialize,
    get_columns,
    get_multi_columns,
    get_redshift_columns,
    get_table_comment,
    get_temp_table_names,
    get_view_definition,
)
from metadata.utils import fqn
from metadata.utils.helpers import clean_up_starting_ending_double_quotes_in_string
from metadata.utils.logger import ingestion_logger
from metadata.utils.sqlalchemy_utils import (
    get_all_table_comments,
    get_all_table_ddls,
    get_table_ddl,
)

if TYPE_CHECKING:
    from sqlalchemy.engine.interfaces import ReflectedColumn

logger = ingestion_logger()

# pylint: disable=protected-access
RedshiftDialectMixin._get_column_info = _get_column_info
RedshiftDialectMixin._get_schema_column_info = _get_schema_column_info
RedshiftDialectMixin.initialize = _redshift_initialize
RedshiftDialectMixin._load_domains = _load_domains
RedshiftDialectMixin.get_columns = get_columns
RedshiftDialectMixin.get_multi_columns = get_multi_columns
PGDialect._get_column_info = _get_pg_column_info
RedshiftDialect.get_all_table_comments = get_all_table_comments
RedshiftDialect.get_table_comment = get_table_comment
RedshiftDialect.get_view_definition = get_view_definition
RedshiftDialect.get_temp_table_names = get_temp_table_names
RedshiftDialect._get_redshift_columns = get_redshift_columns
RedshiftDialect._get_all_relation_info = (  # pylint: disable=protected-access
    _get_all_relation_info
)
Inspector.get_all_table_ddls = get_all_table_ddls
Inspector.get_table_ddl = get_table_ddl


class RedshiftSource(ExternalTableLineageMixin, LifeCycleQueryMixin, CommonDbSourceService, MultiDBSource):
    """
    Implements the necessary methods to extract
    Database metadata from Redshift Source
    """

    def __init__(
        self,
        config: WorkflowSource,
        metadata,
        incremental_configuration: IncrementalConfig,
    ):
        super().__init__(config, metadata)
        self.constraint_details: dict[str, dict[str, set[str] | list[dict[str, str]]]] = {}
        self.life_cycle_query = REDSHIFT_LIFE_CYCLE_QUERY
        self.context.get_global().deleted_tables = []
        self.incremental = incremental_configuration
        self.incremental_table_processor: RedshiftIncrementalTableProcessor | None = None
        self.external_location_map = {}
        self.datashare = RedshiftDatashareCatalog(lambda: self.connection)
        # How the database currently being walked is read. Chosen per database in
        # `get_database_names`; every read below goes through it.
        self.strategy: RedshiftMetadataStrategy = BaseStrategy(self)

        if self.incremental.enabled:
            logger.info(
                "Starting Incremental Metadata Extraction.\n\t Considering Table changes from %s",
                self.incremental.start_datetime_utc,
            )

    @classmethod
    def create(cls, config_dict, metadata: OpenMetadata, pipeline_name: str | None = None):
        config: WorkflowSource = WorkflowSource.model_validate(config_dict)
        connection: RedshiftConnection = config.serviceConnection.root.config
        if not isinstance(connection, RedshiftConnection):
            raise InvalidSourceException(f"Expected RedshiftConnection, but got {connection}")
        incremental_config = IncrementalConfig.create(config.sourceConfig.config.incremental, pipeline_name, metadata)  # pyright: ignore[reportAttributeAccessIssue]
        return cls(config, metadata, incremental_config)

    def get_location_path(self, table_name: str, schema_name: str) -> str | None:
        """
        Method to fetch the location path of the table
        """
        return self.external_location_map.get((self.context.get().database, schema_name, table_name))

    def _clear_reflection_cache(self) -> None:
        """Clear the SQLAlchemy inspector's info_cache to release
        cached column / relation data from prior schemas.

        This prevents unbounded memory growth when ingesting many
        schemas, since _get_schema_column_info, get_columns, and
        _get_all_relation_info all use @reflection.cache.
        """
        try:
            if hasattr(self.inspector, "info_cache"):
                self.inspector.info_cache.clear()
        except Exception as exc:
            logger.debug(f"Failed to clear reflection cache: {exc}")

    def query_table_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        """
        Handle custom table types
        """
        # Clear cached column / relation data from prior schemas to
        # prevent unbounded memory growth (issue #20649)
        self._clear_reflection_cache()

        return self.strategy.table_names_and_types(schema_name)

    def query_view_names_and_types(self, schema_name: str) -> Iterable[TableNameAndType]:
        """
        Connect to the source database to get the view
        name and type. By default, use the inspector method
        to get the names and pass the View type.

        This is useful for sources where we need fine-grained
        logic on how to handle table types, e.g., material views,...
        """
        return []

    def get_configured_database(self) -> str | None:
        if not self.service_connection.ingestAllDatabases:
            return self.service_connection.database
        return None

    def get_database_names_raw(self) -> Iterable[str]:
        # `SHOW DATABASES` already lists the databases while classifying them, and
        # unlike `pg_database` it leaves out template0/template1/padb_harvest -
        # system databases the walk would otherwise try to connect to. Falls back
        # to `pg_database` on a cluster or role that cannot run it.
        # Only a source that lists *every* database may drive the walk. The
        # classifier fallback is not one, and a short list here would have
        # `markDeletedDatabases` mark live databases and their contents deleted.
        inventory = self.datashare.database_inventory
        if inventory is not None:
            yield from inventory
        else:
            yield from self._execute_database_query(REDSHIFT_GET_DATABASE_NAMES)

    def _set_incremental_table_processor(self, database: str):
        """Prepares the needed data for doing incremental metadata extraction for a given database.

        1. Queries Redshift to get the changes done after the `self.incremental.start_datetime_utc`
        2. Sets the table map with the changes within the RedshiftIncrementalTableProcessor
        3. Sets the deleted tables in the context
        """
        if self.incremental.enabled:
            self.incremental_table_processor = RedshiftIncrementalTableProcessor.create(
                self.connection, self.inspector.default_schema_name
            )

            self.incremental_table_processor.set_table_map(
                database=database, start_date=self.incremental.start_datetime_utc
            )

            self.context.get_global().deleted_tables.extend(
                fqn.build(
                    metadata=self.metadata,
                    entity_type=Table,
                    service_name=self.context.get().database_service,
                    database_name=database,
                    schema_name=schema_name,
                    table_name=table_name,
                )
                for schema_name, table_name in self.incremental_table_processor.get_deleted()
            )

    def set_external_location_map(self, database_name: str) -> None:
        self.external_location_map.clear()
        with self.engine.connect() as conn:
            results = conn.execute(
                text(REDSHIFT_EXTERNAL_TABLE_LOCATION),
                {"database_name": database_name},
            ).all()
        self.external_location_map = {(database_name, row.schemaname, row.tablename): row.location for row in results}

    def _filtered_database_names_for_totals(self) -> list[str]:
        """Filtered database names for the progress denominator. Single configured
        database when ``ingestAllDatabases`` is off, else the filtered result of the
        lightweight ``pg_database`` enumeration. Emits no status side effects."""
        configured_db = self.get_configured_database()
        if configured_db:
            result = [configured_db]
        else:
            result = [db for db in self.get_database_names_raw() if not self._is_database_filtered(db)]
        return result

    def _schema_names_by_database(self) -> "dict[str, list[str]] | None":
        """``{database: [schema_names]}`` for every visible database from a single
        cross-database ``SVV_ALL_SCHEMAS`` — one round-trip, no per-database
        reconnect. Returns ``None`` when the view is unavailable (older cluster or
        restricted role) so the caller falls back to reconcile-only."""
        try:
            rows = self.connection.execute(text(REDSHIFT_GET_ALL_SCHEMAS)).fetchall()
        except Exception as exc:  # pylint: disable=broad-except
            logger.warning(
                "SVV_ALL_SCHEMAS unavailable (%s); progress schema total will reconcile during the walk.",
                exc,
            )
            return None
        by_database: dict[str, list[str]] = {}
        for row in rows:
            database_name = row[0]
            schema_name = row[1]
            if database_name is not None and schema_name is not None:
                by_database.setdefault(str(database_name), []).append(str(schema_name))
        return by_database

    def declare_progress_totals(self, totals: TotalsDeclarer) -> None:
        """Seed the run-level ``Database`` and ``DatabaseSchema`` counters upfront.
        ``Database`` is the filtered DB count; ``DatabaseSchema`` is the post-filter
        schema count per database from the cross-database ``SVV_ALL_SCHEMAS``. When
        that view is unavailable the schema counter is marked reconcilable so the
        walk fills its total instead."""
        database_names = self._filtered_database_names_for_totals()
        totals.set_total(Database.__name__, len(database_names))
        schemas_by_database = self._schema_names_by_database()
        if schemas_by_database is None:
            totals.mark_reconcilable(DatabaseSchema.__name__)
        else:
            for database_name in database_names:
                kept = [
                    schema_name
                    for schema_name in schemas_by_database.get(database_name, [])
                    if not self._is_schema_filtered(database_name, schema_name)
                ]
                totals.seed_scope_total(DatabaseSchema.__name__, database_name, len(kept))

    def get_database_names(self) -> Iterable[str]:
        if not self.config.serviceConnection.root.config.ingestAllDatabases:  # pyright: ignore[reportAttributeAccessIssue]
            configured_db = self.config.serviceConnection.root.config.database  # pyright: ignore[reportAttributeAccessIssue]
            self._set_incremental_table_processor(configured_db)
            self.set_external_location_map(configured_db)
            yield configured_db
        else:
            # Resolved while the connection is still healthy, so that a failure to
            # connect can be told apart from a datashare database.
            shared_databases = self.datashare.shared_database_names
            for new_database in self.get_database_names_raw():
                self.strategy = BaseStrategy(self)
                if self._is_database_filtered(new_database):
                    database_fqn = fqn.build(
                        self.metadata,
                        entity_type=Database,
                        service_name=self.context.get().database_service,  # pyright: ignore[reportAttributeAccessIssue]
                        database_name=new_database,
                    )
                    self.status.filter(database_fqn, "Database Filtered Out")
                    continue

                # A database the cluster does not hold locally keeps its metadata in
                # the cross-database catalog views only - `pg_catalog` inside it is
                # empty even where it accepts a connection, which a datashare
                # database does - so what it is decides how to read it, not whether
                # it can be connected to.
                if new_database in shared_databases:
                    datashare_strategy = self._datashare_strategy(new_database)
                    if datashare_strategy:
                        self.strategy = datashare_strategy
                        yield new_database
                    continue

                try:
                    self.set_inspector(database_name=new_database)
                    # `set_inspector` only builds a lazy engine, so without this a
                    # refusal would surface inside whichever query ran first and be
                    # indistinguishable from a permission error on that query. The
                    # connection is cached, so the queries below reuse it.
                    self.connection  # noqa: B018  # pylint: disable=pointless-statement
                except Exception as exc:
                    # Anything reaching here the cluster reports as local, so the
                    # catalog views are not an alternative source for it: a local
                    # database that cannot be connected to is a plain failure. A
                    # cluster that classifies nothing therefore behaves as it did
                    # before any of this.
                    logger.debug(traceback.format_exc())
                    logger.error(f"Error trying to connect to database {new_database}: {exc}")
                    continue

                try:
                    self._set_incremental_table_processor(new_database)
                    self.set_external_location_map(new_database)
                except Exception as exc:
                    logger.debug(traceback.format_exc())
                    logger.error("Error preparing database %s: %s", new_database, exc)
                    continue

                yield new_database

    def _datashare_strategy(self, database_name: str) -> DatashareStrategy | None:
        """Strategy for reading a non-local database from the cross-database
        catalog views, or None when it cannot be read that way.

        The views are cross-database but the connection still has to point at a
        database that can be connected to, so it is moved to the configured one
        first - the walk has otherwise left it on whichever database it looked at
        last.
        """
        try:
            self.set_inspector(database_name=self.service_connection.database)
        except Exception as exc:  # pylint: disable=broad-except
            logger.warning("Could not restore the connection to [%s]: %s", self.service_connection.database, exc)
            return None
        # Claim the database only when the catalog views can actually see inside
        # it, so a database we cannot read is skipped with an explanation instead
        # of being registered with no schemas.
        # An exception here would escape the producer and lose every later
        # database, so it is reported and this one is skipped.
        try:
            schema_names = self.datashare.get_schema_names(database_name)
        except Exception as exc:  # pylint: disable=broad-except
            logger.warning("Could not read the catalog views for [%s]: %s", database_name, exc)
            return None
        if not schema_names:
            logger.warning(
                "Database [%s] is not local and the catalog views report no schemas for it, so it "
                "is skipped. A catalog database mounted from Glue needs an IAM-authenticated "
                "session to be readable, and a datashare whose consumer is publicly accessible "
                "needs PUBLICACCESSIBLE set on it.",
                database_name,
            )
            return None
        logger.info(
            "Database [%s] is not local; reading its metadata from the cross-database catalog views.",
            database_name,
        )
        # Populated from the database we just left; nothing repopulates it while
        # reading from the catalog views.
        self.external_location_map.clear()
        return DatashareStrategy(self, database_name, schema_names, self.datashare)

    def get_raw_database_schema_names(self) -> Iterable[str]:
        yield from self.strategy.schema_names()

    def _get_columns_internal(
        self,
        schema_name: str,
        table_name: str,
        db_name: str,
        inspector: Inspector,
        table_type: TableType = None,  # pyright: ignore[reportArgumentType] - matches the base signature
    ) -> "list[ReflectedColumn]":
        return self.strategy.columns(schema_name, table_name, db_name, inspector, table_type)

    def get_table_description(  # pyright: ignore[reportIncompatibleMethodOverride] - the base is a staticmethod
        self, schema_name: str, table_name: str, inspector: Inspector
    ) -> str | None:
        return self.strategy.table_description(schema_name, table_name, inspector)

    def get_schema_definition(
        self,
        table_type: TableType,
        table_name: str,
        schema_name: str,
        inspector: Inspector,
    ) -> str | None:
        return self.strategy.schema_definition(table_type, table_name, schema_name, inspector)

    def process_additional_table_constraints(self, column: dict, table_constraints: list[TableConstraint]) -> None:
        """
        Process DIST_KEY & SORT_KEY column properties
        """

        if column.get("distkey"):
            table_constraints.append(
                TableConstraint(
                    constraintType=ConstraintType.DIST_KEY,
                    columns=[column.get("name")],
                )
            )

        if column.get("sortkey"):
            table_constraints.append(
                TableConstraint(
                    constraintType=ConstraintType.SORT_KEY,
                    columns=[column.get("name")],
                )
            )

    def get_stored_procedures(self) -> Iterable[RedshiftStoredProcedure]:
        """List Snowflake stored procedures"""
        if self.source_config.includeStoredProcedures and self.strategy.supports_stored_procedures:
            results = self.connection.execute(
                text(
                    REDSHIFT_GET_STORED_PROCEDURES.format(
                        schema_name=self.context.get().database_schema,
                    )
                )
            ).all()
            for row in results:
                stored_procedure = RedshiftStoredProcedure.model_validate(row._asdict())
                if self.is_stored_procedure_filtered(stored_procedure.name):
                    continue
                yield stored_procedure

    def yield_stored_procedure(
        self, stored_procedure: RedshiftStoredProcedure
    ) -> Iterable[Either[CreateStoredProcedureRequest]]:
        """Prepare the stored procedure payload"""

        try:
            stored_procedure_request = CreateStoredProcedureRequest(
                name=EntityName(stored_procedure.name),
                storedProcedureCode=StoredProcedureCode(
                    language=Language.SQL,
                    code=stored_procedure.definition,
                ),
                databaseSchema=fqn.build(
                    metadata=self.metadata,
                    entity_type=DatabaseSchema,
                    service_name=self.context.get().database_service,
                    database_name=self.context.get().database,
                    schema_name=self.context.get().database_schema,
                ),
            )
            yield Either(right=stored_procedure_request)

            self.register_record_stored_proc_request(stored_procedure_request)

        except Exception as exc:
            yield Either(
                left=StackTraceError(
                    name=stored_procedure.name,
                    error=f"Error yielding Stored Procedure [{stored_procedure.name}] due to [{exc}]",
                    stackTrace=traceback.format_exc(),
                )
            )

    def mark_tables_as_deleted(self):
        """
        Use the current inspector to mark tables as deleted
        """
        if self.incremental.enabled:
            if not self.context.get().__dict__.get("database"):
                raise ValueError("No Database found in the context. We cannot run the table deletion.")

            if self.source_config.markDeletedTables:
                logger.info(f"Mark Deleted Tables set to True. Processing database [{self.context.get().database}]")
                yield from delete_entity_by_name(
                    self.metadata,
                    entity_type=Table,
                    entity_names=self.context.get_global().deleted_tables,
                    recursive=self.source_config.markDeletedTables,
                )
        else:
            yield from super().mark_tables_as_deleted()

    def _get_columns_with_constraints(
        self,
        schema_name: str,
        table_name: str,
        *args,
        **kwargs,
    ) -> tuple[list[str], list[list[str]], list[dict]]:
        """Fetch constraint for a specific schema and table

        Args:
            schema_name (str): schema name
            table_name (str): table name

        Returns:
            tuple[list, list, list]: primary key columns, one column list per unique
            constraint, and foreign key definitions
        """
        constraints = self.constraint_details.get(f"{schema_name}.{table_name}", {})
        if not constraints:
            return [], [], []
        pkeys = [clean_up_starting_ending_double_quotes_in_string(p) for p in constraints.get("pkey", set())]
        ukeys = [clean_up_starting_ending_double_quotes_in_string(p) for p in constraints.get("ukey", set())]

        fkeys = []
        fkey_constraints: list[dict[str, str]] = constraints.get("fkey", [])
        for fkey_constraint in fkey_constraints:
            fkey_constraint.update(
                {
                    "constrained_columns": [
                        clean_up_starting_ending_double_quotes_in_string(column)
                        for column in fkey_constraint.get("constrained_columns")
                    ],
                    "referred_columns": [
                        clean_up_starting_ending_double_quotes_in_string(column)
                        for column in fkey_constraint.get("referred_columns")
                    ],
                }
            )
            fkeys.append(fkey_constraint)

        # A table with no unique key has no unique constraint, not one with no columns.
        return pkeys, [ukeys] if ukeys else [], fkeys

    def _set_constraint_details(self, schema_name: str):
        """Get all the column constraints in a given schema

        Args:
            schema_name (str): schema name
        """
        self.constraint_details = {}  # reset constraint_details dict when fetching for a new schema

        rows = self.connection.execute(
            sql.text(REDSHIFT_GET_ALL_CONSTRAINTS),
            {"schema": schema_name},
        )

        # Track which FK constraint definitions have already been extracted per
        # table.  The query joins pg_constraint to pg_attribute via
        # ANY(t.conkey), so a FK spanning N columns produces N identical rows
        # (same condef, same conkey).  Without deduplication, _extract_fkeys
        # would be called N times and append N identical dicts to the fkey list.
        seen_fkey_codefs: dict[str, set[str]] = {}

        database = self.connection.engine.url.database

        for row in rows or []:
            schema_table_name = f"{row.schema}.{row.table_name}"
            schema_table_constraints = self.constraint_details.setdefault(schema_table_name, {})
            if row.constraint_type == "p":
                pkey = schema_table_constraints.setdefault("pkey", set())
                pkey.add(row.column_name)
            if row.constraint_type == "f":
                seen = seen_fkey_codefs.setdefault(schema_table_name, set())
                if row.condef in seen:
                    continue
                seen.add(row.condef)
                fkey_constraint = {
                    "key": row.conkey,
                    "condef": row.condef,
                    "database": database,
                }
                extracted_fkey = self._extract_fkeys(fkey_constraint)
                fkey: list[dict[str, str]] = schema_table_constraints.setdefault("fkey", [])
                fkey.extend(extracted_fkey)
            if row.constraint_type == "u":
                ukey = schema_table_constraints.setdefault("ukey", set())
                ukey.add(row.column_name)

    def _extract_fkeys(self, fkey_constraint: dict) -> list[dict[str, str]]:
        """extract foreign keys from rows

        Args:
            uniques (dict): _description_
        """
        fkeys = []

        m = FOREIGN_KEY_RE.match(fkey_constraint["condef"])
        colstring = m.group("referred_columns")
        referred_columns = SQL_IDENTIFIER_RE.findall(colstring)
        referred_table = m.group("referred_table")
        (referred_table,) = self.engine.dialect.identifier_preparer.unformat_identifiers(referred_table)
        referred_schema = m.group("referred_schema")
        colstring = m.group("columns")
        constrained_columns = SQL_IDENTIFIER_RE.findall(colstring)
        fkey_d = {
            "name": fkey_constraint["key"],
            "constrained_columns": constrained_columns,
            "referred_schema": referred_schema,
            "referred_table": referred_table,
            "referred_columns": referred_columns,
            "referred_database": fkey_constraint["database"],
        }
        fkeys.append(fkey_d)

        return fkeys
