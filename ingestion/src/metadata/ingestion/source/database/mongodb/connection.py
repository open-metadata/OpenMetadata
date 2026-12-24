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
from pymongo.errors import ConfigurationError, ServerSelectionTimeoutError

from metadata.core.connections.test_connection import ErrorPack, Matchers, StepName, check, exception_chain, when
from metadata.core.connections.test_connection.check import CheckError
from metadata.core.connections.test_connection.checks.database import DatabaseStep
from metadata.core.connections.test_connection.checks.summary import count, enumerated
from metadata.core.connections.test_connection.network import NETWORK_ERRORS
from metadata.core.connections.test_connection.records import Diagnosis, Evidence
from metadata.generated.schema.entity.services.connections.database.mongoDBConnection import (
    MongoDBConnection as MongoDBConnectionConfig,
)
from metadata.ingestion.connections.builders import get_connection_url_common
from metadata.ingestion.connections.connection import BaseConnection
from metadata.utils.constants import DEFAULT_DATABASE

if TYPE_CHECKING:
    from metadata.core.connections.lifetime import Borrowed
    from metadata.core.connections.test_connection import ChecksProvider, Matcher
    from metadata.core.connections.test_connection.scope import ProbeScope

# MongoDB's own databases: probed only after every user database, since a scoped user
# is commonly refused on them.
SYSTEM_DATABASES = ("admin", "config", "local")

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


def _user_databases_first(names: list[str]) -> list[str]:
    return sorted(names, key=lambda name: name in SYSTEM_DATABASES)


class MongoDBChecks:
    """Test-connection checks for MongoDB.

    ``GetCollections`` lists collections in the first database ingestion would read:
    the configured ``databaseSchema``, else the first listed database
    ``schemaFilterPattern`` keeps, user databases before MongoDB's own.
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
        command = "listDatabases"
        try:
            candidates = [pinned] if pinned else _user_databases_first(self._client.client.list_database_names())
            target = next((name for name in candidates if self._keeps(name)), None)
            if target is None:
                return _no_kept_database(command)
            command = f"listCollections ({target})"
            names = self._client.client.get_database(target).list_collection_names()
        except Exception as cause:
            raise CheckError(cause, Evidence(command=command)) from cause
        # An empty listing still proves the user may read the database.
        caveat = None
        if not names:
            caveat = Diagnosis(
                title="No collections visible",
                remediation=f"Database '{target}' lists no collection. Verify the user's roles, or that "
                "schemaFilterPattern keeps the databases you expect.",
            )
        return Evidence(
            summary=f"{count(len(names), 'collection')} in database '{target}'", command=command, caveat=caveat
        )

    def _keeps(self, database: str) -> bool:
        catalog = self._connection.__dict__.get("databaseName") or DEFAULT_DATABASE
        return self._scope.keeps_schema(database, catalog)


def _no_kept_database(command: str) -> Evidence:
    return Evidence(
        summary="no database the filters keep",
        command=command,
        caveat=Diagnosis(
            title="Filters keep no database",
            remediation="schemaFilterPattern excludes every database the user can list (or the configured "
            "databaseSchema), so ingestion would collect nothing as configured.",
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
