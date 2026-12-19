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
Source connection handler for the AWS Glue Data Catalog.

Glue has no SQL engine and no host:port: a check's reported ``command`` is the
boto3 API operation it exercised, and failures arrive as botocore ``ClientError``s.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import TYPE_CHECKING, Any

from metadata.clients.aws_client import AWSClient
from metadata.core.connections.test_connection import ErrorPack, check, when
from metadata.core.connections.test_connection.aws import AWS_ERRORS, aws_code
from metadata.core.connections.test_connection.check import CheckError
from metadata.core.connections.test_connection.checks.database import DatabaseStep
from metadata.core.connections.test_connection.checks.summary import count, enumerated, more_suffix
from metadata.core.connections.test_connection.records import Diagnosis, Evidence
from metadata.core.connections.test_connection.scope import ProbeScope, probe_first
from metadata.generated.schema.entity.services.connections.database.glueConnection import (
    GlueConnection as GlueConnectionConfig,
)
from metadata.ingestion.connections.connection import BaseConnection

if TYPE_CHECKING:
    from collections.abc import Iterator

    from metadata.core.connections.lifetime import Borrowed
    from metadata.core.connections.test_connection import ChecksProvider
    from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
        DatabaseServiceMetadataPipeline,
    )
    from metadata.generated.schema.type.filterPattern import FilterPattern


# A check only needs to prove the catalog can be listed, not enumerate all of it.
DEFAULT_LIST_LIMIT = 100

# Catalogs commonly lead with an empty 'default' database, so the table probe keeps
# looking past it - bounded, since each database costs a GetTables call.
MAX_DATABASES_TO_PROBE = 10

# A selective tableFilterPattern can match nothing in a large database; cap the tables
# the whole probe reads so the check cannot outrun its step timeout.
# ADR:2026-10-27-glue-test-connection-probes-what-ingestion-reads
MAX_TABLES_TO_SCAN = 1000

# Likewise for a selective databaseFilterPattern or schemaFilterPattern: cap the
# databases read while looking for targeted ones.
MAX_DATABASES_TO_SCAN = 1000

# Ingestion keeps the first 128 characters of a Glue table name and filters on that.
TABLE_NAME_MAX_LENGTH = 128


# Only what is specific to Glue: its IAM actions and its not-found code.
# Authentication, region, endpoint and network failures come from AWS_ERRORS.
GLUE_ERRORS = ErrorPack(
    when(aws_code("AccessDenied", "AccessDeniedException")).diagnose(
        "Not authorized",
        fix="Grant glue:GetDatabases and glue:GetTables to the identity used, and check any "
        "Lake Formation permissions on the catalog.",
    ),
    # Only from GetTables; a GetDatabases listing returns an empty list instead.
    when(aws_code("EntityNotFoundException")).diagnose(
        "Glue database not found",
        fix="The database disappeared from the catalog while the connection was being tested; re-run the test.",
    ),
).including(AWS_ERRORS)


def _paginate(client: Any, operation: str, key: str, limit: int, **kwargs: Any) -> list[Any]:
    """Return at most ``limit + 1`` items - one past the cap, so the caller can
    report "more exist" without crawling the whole catalog."""
    paginator = client.get_paginator(operation)
    pages = paginator.paginate(PaginationConfig={"MaxItems": limit + 1}, **kwargs)
    return [item for page in pages for item in page.get(key, [])]


def list_databases(client: Any, limit: int = DEFAULT_LIST_LIMIT) -> Evidence:
    """Enumerate the Glue databases the identity can see, reporting at most ``limit``.

    Lake Formation filters the response instead of raising, so zero grants read
    exactly like an empty catalog: both surface as a caveat, never a failure."""
    command = "glue:GetDatabases"
    try:
        databases = _paginate(client, "get_databases", "DatabaseList", limit)
    except Exception as cause:
        raise CheckError(cause, Evidence(command=command)) from cause
    caveat = None
    if not databases:
        caveat = Diagnosis(
            title="No databases visible",
            remediation="The catalog in awsRegion may be empty, or Lake Formation may be filtering "
            "it out: grant the identity DESCRIBE on the databases it should read. Ingestion would "
            "collect nothing as configured.",
        )
    shown = min(len(databases), limit)
    summary = enumerated(shown, "database") + more_suffix(shown, len(databases) > limit)
    return Evidence(summary=summary, command=command, caveat=caveat)


@dataclass(frozen=True)
class GlueFilters:
    """The filter patterns the probe honors, matched as ingestion matches them: the
    database pattern against the catalog ID, the schema pattern against the Glue
    database name and the table pattern against the table name - or against their
    fully qualified names when ``service_name`` is set (``useFqnForFiltering``).

    Glue's mapping onto the shared ``ProbeScope``: a Glue database is a schema, and
    its catalog ID (or ``databaseName``) is the database."""

    database: FilterPattern | None = None
    schema: FilterPattern | None = None
    table: FilterPattern | None = None
    service_name: str | None = None
    database_name: str | None = None

    @classmethod
    def of(cls, connection: GlueConnectionConfig) -> GlueFilters:
        """The connection's default patterns, for a test run outside an ingestion pipeline."""
        return cls.from_scope(ProbeScope.of_connection(connection), connection)

    @classmethod
    def of_pipeline(
        cls, connection: GlueConnectionConfig, pipeline: DatabaseServiceMetadataPipeline, service_name: str | None
    ) -> GlueFilters:
        """The patterns an ingestion run filters by, which can differ from the connection's defaults."""
        return cls.from_scope(ProbeScope.of_pipeline(pipeline, service_name), connection)

    @classmethod
    def from_scope(cls, scope: ProbeScope, connection: GlueConnectionConfig) -> GlueFilters:
        # With databaseName set, ingestion labels every catalog with it and skips the database filter.
        return cls(
            database=None if connection.databaseName else scope.database,
            schema=scope.schema,
            table=scope.table,
            service_name=scope.service_name,
            database_name=connection.databaseName,
        )

    def excludes_database(self, database: dict[str, Any]) -> bool:
        catalog_id = database.get("CatalogId")
        scope = self._scope()
        excluded_catalog = bool(catalog_id) and not scope.keeps_database(catalog_id)
        return excluded_catalog or not scope.keeps_schema(database["Name"], self._database_of(database))

    def excludes_table(self, database: dict[str, Any], table_name: str) -> bool:
        return not self._scope().keeps_table(
            table_name[:TABLE_NAME_MAX_LENGTH], database["Name"], self._database_of(database)
        )

    def _database_of(self, database: dict[str, Any]) -> str | None:
        return self.database_name or database.get("CatalogId")

    def _scope(self) -> ProbeScope:
        return ProbeScope(database=self.database, schema=self.schema, table=self.table, service_name=self.service_name)


def _databases(client: Any) -> Iterator[dict[str, Any]]:
    """Page the Glue databases lazily, one past ``MAX_DATABASES_TO_SCAN`` so reading it
    proves more databases exist."""
    config = {"MaxItems": MAX_DATABASES_TO_SCAN + 1}
    for page in client.get_paginator("get_databases").paginate(PaginationConfig=config):
        yield from page.get("DatabaseList", [])


def _targeted_tables(
    client: Any, database: dict[str, Any], filters: GlueFilters, limit: int, budget: int
) -> tuple[list[Any], int]:
    """Return at most ``limit + 1`` of the database's tables the table filter keeps,
    paging past excluded ones, and how many tables were read. Reads at most
    ``budget`` tables, so a filter that keeps nothing cannot scan a whole catalog."""
    kwargs: dict[str, Any] = {"DatabaseName": database["Name"], "PaginationConfig": {"MaxItems": budget}}
    # Name the database's own catalog, as ingestion does.
    if database.get("CatalogId"):
        kwargs["CatalogId"] = database["CatalogId"]
    tables, scanned = [], 0
    for page in client.get_paginator("get_tables").paginate(**kwargs):
        for table in page.get("TableList", []):
            scanned += 1
            if filters.excludes_table(database, table["Name"]):
                continue
            tables.append(table)
            if len(tables) > limit:
                return tables, scanned
    return tables, scanned


def list_tables(client: Any, filters: GlueFilters | None = None, limit: int = DEFAULT_LIST_LIMIT) -> Evidence:
    """Prove tables can be listed, probing the databases the filters target until
    one exposes a table they keep, reading at most ``MAX_TABLES_TO_SCAN`` tables.

    The filters apply while paging, not after a capped listing: the targeted database
    can sort well past the cap, and a database the filters exclude - one the identity
    may not even be allowed to read - must never be probed. Stopping at the first
    database would report zero tables for a healthy catalog that merely leads with an
    empty one. Nothing here fails the step except a kept database that cannot be read:
    an empty catalog is already flagged by ``list_databases``, and Lake Formation
    returns an empty list rather than an error when grants are missing."""
    filters = filters or GlueFilters()
    command = "glue:GetDatabases"
    budget = MAX_TABLES_TO_SCAN

    def probe(database: dict[str, Any]) -> Evidence | None:
        nonlocal command, budget
        name = database["Name"]
        command = f"glue:GetTables (DatabaseName={name})"
        tables, scanned = _targeted_tables(client, database, filters, limit, budget)
        budget -= scanned
        if tables:
            return Evidence(summary=_tables_summary(tables, name, limit, budget_spent=budget <= 0), command=command)
        if budget <= 0:
            return Evidence(
                summary=f"no kept table in the first {count(MAX_TABLES_TO_SCAN, 'table')} read",
                command=command,
                caveat=_scan_budget_caveat(
                    f"The filters excluded every table among the first {MAX_TABLES_TO_SCAN} read",
                    "tableFilterPattern keeps the tables",
                ),
            )
        # Resuming may request the next GetDatabases page; a failure there must not name this probe.
        command = "glue:GetDatabases"
        return None

    try:
        run = probe_first(
            _databases(client),
            keep=lambda database: not filters.excludes_database(database),
            probe=probe,
            scan_limit=MAX_DATABASES_TO_SCAN,
            probe_limit=MAX_DATABASES_TO_PROBE,
        )
    except Exception as cause:
        raise CheckError(cause, Evidence(command=command)) from cause
    if run.found is not None:
        return run.found[1]
    if run.cut_short:
        return _database_budget_spent(run.probed, command)
    if not run.probed:
        return Evidence(summary="no databases available to probe", command=command, caveat=_no_tables_caveat())
    return Evidence(
        summary=f"no tables in the first {count(run.probed, 'database')}",
        command=command,
        caveat=_no_tables_caveat(),
    )


def _no_tables_caveat() -> Diagnosis:
    return Diagnosis(
        title="No tables visible",
        remediation="No database exposed a table. Verify the identity's Glue permissions and any "
        "Lake Formation DESCRIBE grants, and that databaseFilterPattern, schemaFilterPattern and "
        "tableFilterPattern are not excluding everything; ingestion would collect nothing as configured.",
    )


def _tables_summary(tables: list[Any], database: str, limit: int, budget_spent: bool) -> str:
    """``3 tables in database 'sales'``, flagging a count cut short by the listing cap
    or by the scan budget - a budget-cut count is a floor, not the database's total."""
    shown = min(len(tables), limit)
    summary = f"{count(shown, 'table')} in database '{database}'" + more_suffix(shown, len(tables) > limit)
    if budget_spent and len(tables) <= limit:
        summary += f" (scan stopped after {MAX_TABLES_TO_SCAN} tables read; more may exist)"
    return summary


def _database_budget_spent(probed: int, command: str) -> Evidence:
    """The database budget ran out with no kept table: either the filters kept no
    database among those read, or the ones they kept exposed no table."""
    read = f"the first {count(MAX_DATABASES_TO_SCAN, 'database')} read"
    if probed:
        summary = f"no tables in the {count(probed, 'kept database')} among {read}"
        found = f"The {count(probed, 'database')} the filters kept among {read} exposed no table"
    else:
        summary = f"no kept database among {read}"
        found = f"The filters excluded every database among {read}"
    return Evidence(
        summary=summary,
        command=command,
        caveat=_scan_budget_caveat(found, "databaseFilterPattern and schemaFilterPattern keep the databases"),
    )


def _scan_budget_caveat(found: str, verify: str) -> Diagnosis:
    # Running out of reads proves nothing about what ingestion collects, so this must
    # not reuse the "would collect nothing" caveat.
    return Diagnosis(
        title="Table probe stopped early",
        remediation=f"{found}, so the probe stopped before finding a table they keep. This does not "
        f"mean ingestion would collect nothing; verify {verify} you expect.",
    )


class GlueChecks:
    """Test-connection checks for the Glue Data Catalog.

    Reading the borrowed client is what builds it, so an assume-role config's STS
    handshake stays behind the gate."""

    errors = GLUE_ERRORS

    def __init__(self, catalog: Borrowed[Any], filters: GlueFilters | None = None) -> None:
        self._catalog = catalog
        self._filters = filters or GlueFilters()

    @check(DatabaseStep.GetDatabases)
    def get_databases(self) -> Evidence:
        return list_databases(self._catalog.client)

    @check(DatabaseStep.GetTables)
    def get_tables(self) -> Evidence:
        return list_tables(self._catalog.client, self._filters)


class GlueConnection(BaseConnection[GlueConnectionConfig, Any]):
    def _get_client(self) -> Any:
        return AWSClient(self.service_connection.awsConfig).get_glue_client()

    def checks(self) -> ChecksProvider:
        return GlueChecks(
            catalog=self.borrow(),
            filters=GlueFilters.from_scope(self.probe_scope(), self.service_connection),
        )
