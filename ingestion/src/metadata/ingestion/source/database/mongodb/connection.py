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
Source connection handler for MongoDB.

MongoDB speaks its own wire protocol, not SQL: a check's reported ``command`` is the
server command it ran, and failures arrive as pymongo errors carrying a server code.
"""

from __future__ import annotations

from typing import TYPE_CHECKING, Any

from pymongo import MongoClient
from pymongo.errors import ConfigurationError, OperationFailure, ServerSelectionTimeoutError

from metadata.core.connections.test_connection import ErrorPack, Matchers, StepName, check, exception_chain, when
from metadata.core.connections.test_connection.check import CheckError
from metadata.core.connections.test_connection.checks.database import DatabaseStep
from metadata.core.connections.test_connection.checks.summary import count, enumerated
from metadata.core.connections.test_connection.network import NETWORK_ERRORS
from metadata.core.connections.test_connection.records import Diagnosis, Evidence
from metadata.core.connections.test_connection.scope import ProbeScope, probe_first
from metadata.generated.schema.entity.services.connections.database.mongoDBConnection import (
    MongoDBConnection as MongoDBConnectionConfig,
)
from metadata.ingestion.connections.builders import get_connection_url_common
from metadata.ingestion.connections.connection import BaseConnection
from metadata.utils.constants import DEFAULT_DATABASE

if TYPE_CHECKING:
    from metadata.core.connections.lifetime import Borrowed
    from metadata.core.connections.test_connection import ChecksProvider, Matcher

# MongoDB's own databases: probed only after every user database, since a scoped user
# is commonly refused on them.
SYSTEM_DATABASES = ("admin", "config", "local")

# Each probed database costs a listCollections call.
MAX_DATABASES_TO_PROBE = 10

# A selective schemaFilterPattern can keep nothing; cap the databases read while looking.
MAX_DATABASES_TO_SCAN = 1000

# Server codes for "this user may not run this command here" and "bad credentials".
UNAUTHORIZED = 13
AUTHENTICATION_FAILED = 18


class MongoDBStep(StepName):
    """The MongoDB-specific step, alongside the shared CheckAccess and GetDatabases."""

    GetCollections = "GetCollections"


def _server_code(*codes: int) -> Matcher:
    """Match a MongoDB server error code anywhere in the cause chain."""
    wanted = frozenset(codes)
    return lambda error: any(getattr(current, "code", None) in wanted for current in exception_chain(error))


MONGODB_ERRORS = ErrorPack(
    when(_server_code(AUTHENTICATION_FAILED)).diagnose(
        "Authentication failed",
        fix="Check the username, password and authentication database (authSource in connectionOptions).",
    ),
    when(_server_code(UNAUTHORIZED)).diagnose(
        "Not authorized",
        fix="Grant the user listCollections on the databases ingestion reads, or narrow schemaFilterPattern "
        "or databaseSchema to databases it can read.",
    ),
    when(Matchers.exception(ServerSelectionTimeoutError)).diagnose(
        "MongoDB is unreachable",
        fix="No server answered in time. Check hostPort, the scheme (mongodb+srv for Atlas), and that "
        "the server accepts connections from where ingestion runs.",
    ),
    when(Matchers.exception(ConfigurationError)).diagnose(
        "Invalid connection configuration",
        fix="Check the scheme, hostPort and connectionOptions.",
    ),
).including(NETWORK_ERRORS)


class _RefusedError(Exception):
    """listCollections was refused on one database; the probe moves on to the next."""


def _user_databases_first(names: list[str]) -> list[str]:
    return sorted(names, key=lambda name: name in SYSTEM_DATABASES)


class MongoDBChecks:
    """Test-connection checks for MongoDB.

    ``GetCollections`` probes a database ingestion would read: the configured
    ``databaseSchema``, else the databases ``schemaFilterPattern`` keeps, user
    databases before MongoDB's own. A database the user may not read moves the probe
    on; it fails only when every probed database refuses.
    ADR:2026-12-10-test-connection-probes-what-ingestion-reads"""

    errors = MONGODB_ERRORS

    def __init__(self, client: Borrowed[MongoClient], connection: MongoDBConnectionConfig, scope: ProbeScope) -> None:
        self._client = client
        self._connection = connection
        self._scope = scope

    @check(DatabaseStep.CheckAccess)
    def check_access(self) -> Evidence:
        command = "buildInfo"
        try:
            self._client.client.server_info()
        except Exception as cause:
            raise CheckError(cause, Evidence(command=command)) from cause
        return Evidence(summary="connection established", command=command)

    @check(DatabaseStep.GetDatabases)
    def get_databases(self) -> Evidence:
        pinned = self._connection.databaseSchema
        if pinned:
            return Evidence(summary=f"configured database '{pinned}'")
        command = "listDatabases"
        try:
            names = self._client.client.list_database_names()
        except Exception as cause:
            raise CheckError(cause, Evidence(command=command)) from cause
        caveat = None
        if not names:
            caveat = Diagnosis(
                title="No databases visible",
                remediation="The user can list no database. Grant it access to the databases to ingest.",
            )
        return Evidence(summary=enumerated(len(names), "database"), command=command, caveat=caveat)

    @check(MongoDBStep.GetCollections)
    def get_collections(self) -> Evidence:
        pinned = self._connection.databaseSchema
        candidates = [pinned] if pinned else None
        command = "listDatabases"
        refusals: list[BaseException] = []

        def probe(database: str) -> Evidence | None:
            nonlocal command
            command = f"listCollections ({database})"
            try:
                names = self._client.client.get_database(database).list_collection_names()
            except OperationFailure as cause:
                if cause.code != UNAUTHORIZED:
                    raise
                refusals.append(cause)
                raise _RefusedError(database) from cause
            if not names:
                return None
            return Evidence(summary=f"{count(len(names), 'collection')} in database '{database}'", command=command)

        try:
            if candidates is None:
                candidates = _user_databases_first(self._client.client.list_database_names())
            run = probe_first(
                candidates,
                keep=self._keeps,
                probe=probe,
                scan_limit=MAX_DATABASES_TO_SCAN,
                probe_limit=MAX_DATABASES_TO_PROBE,
                skip_on=(_RefusedError,),
            )
        except Exception as cause:
            raise CheckError(cause, Evidence(command=command)) from cause
        if run.found is not None:
            return run.found[1]
        if run.skipped and len(run.skipped) == run.probed:
            raise CheckError(refusals[-1], Evidence(command=command)) from refusals[-1]
        return self._nothing_found(run.probed, run.cut_short, command)

    def _keeps(self, database: str) -> bool:
        catalog = self._connection.__dict__.get("databaseName") or DEFAULT_DATABASE
        return self._scope.keeps_schema(database, catalog)

    def _nothing_found(self, probed: int, cut_short: bool, command: str) -> Evidence:
        if cut_short:
            return Evidence(
                summary=f"no collections found in the first {count(MAX_DATABASES_TO_SCAN, 'database')} listed",
                command=command,
                caveat=Diagnosis(
                    title="Database probe stopped early",
                    remediation=f"The probe stopped after reading {MAX_DATABASES_TO_SCAN} databases without finding "
                    f"{'a kept one with collections' if probed else 'one the filters keep'}. Ingestion still reads "
                    "the rest; set databaseSchema to probe a specific database.",
                ),
            )
        if not probed:
            return Evidence(
                summary="no database the filters keep",
                command=command,
                caveat=Diagnosis(
                    title="Filters keep no database",
                    remediation="schemaFilterPattern (or databaseSchema) excludes every database the user can "
                    "list, so ingestion would collect nothing as configured.",
                ),
            )
        return Evidence(
            summary=f"no collections in the first {count(probed, 'kept database')}",
            command=command,
            caveat=Diagnosis(
                title="No collections visible",
                remediation="The databases the filters keep expose no collection. Verify the user's roles and "
                "that schemaFilterPattern keeps the databases you expect.",
            ),
        )


class MongoDBConnection(BaseConnection[MongoDBConnectionConfig, MongoClient]):
    def _get_client(self) -> MongoClient:
        connection = self.service_connection
        mongo_url = get_connection_url_common(connection)
        args: dict[str, Any] = {}

        # Extended timeout configuration in connectionOptions:
        # serverSelectionTimeoutMS, connectTimeoutMS, socketTimeoutMS
        if connection.connectionOptions and connection.connectionOptions.root:
            args = connection.connectionOptions.root

        client = MongoClient(mongo_url, **args)  # pyright: ignore[reportArgumentType]
        self._on_close(client.close)
        return client

    def checks(self) -> ChecksProvider:
        return MongoDBChecks(client=self.borrow(), connection=self.service_connection, scope=self.probe_scope())
