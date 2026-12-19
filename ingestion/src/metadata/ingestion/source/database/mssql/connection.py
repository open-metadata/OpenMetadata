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
Source connection handler
"""

from __future__ import annotations

from copy import deepcopy
from dataclasses import replace
from typing import TYPE_CHECKING, Any

from sqlalchemy.engine import Engine
from sqlalchemy.event import listen

from metadata.core.connections.test_connection import ErrorPack, Matchers, check, when
from metadata.core.connections.test_connection.checks.database import (
    DEFAULT_SAMPLE_ROWS,
    DatabaseStep,
    list_schemas,
    ping,
    run_sql,
)
from metadata.core.connections.test_connection.checks.summary import enumerated
from metadata.core.connections.test_connection.classifier import exception_chain
from metadata.core.connections.test_connection.network import NETWORK_ERRORS
from metadata.core.connections.test_connection.records import Diagnosis, Evidence
from metadata.generated.schema.entity.services.connections.database.mssqlConnection import (
    MssqlConnection as MssqlConnectionConfig,
)
from metadata.generated.schema.entity.services.connections.database.mssqlConnection import (
    MssqlScheme,
)
from metadata.ingestion.connections.builders import (
    create_generic_db_connection,
    get_connection_args_common,
    get_connection_options_dict,
    get_connection_url_common,
    init_empty_connection_arguments,
)
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.connections.test_connections import SourceConnectionException
from metadata.ingestion.source.database.azuresql.connection import (
    DEFAULT_SQL_SERVER_PORT,
)
from metadata.ingestion.source.database.azuresql.connection import (
    get_connection_url as get_pyodbc_connection_url,
)
from metadata.ingestion.source.database.mssql.queries import (
    MSSQL_GET_CURRENT_DATABASE,
    MSSQL_GET_DATABASE,
    MSSQL_TEST_GET_QUERIES,
    MSSQL_TEST_GET_QUERIES_FROM_QUERY_STORE,
    MSSQL_TEST_GET_QUERIES_FROM_TABLE,
    MSSQL_TEST_GET_TABLES,
    MSSQL_TEST_GET_VIEWS,
)
from metadata.ingestion.source.database.mssql.utils import get_query_store_status

if TYPE_CHECKING:
    from collections.abc import Sequence

    from metadata.core.connections.lifetime import Borrowed
    from metadata.core.connections.test_connection import ChecksProvider
    from metadata.core.connections.test_connection.classifier import Matcher


DEFAULT_ODBC_DRIVER = "ODBC Driver 18 for SQL Server"
FREETDS_ODBC_DRIVER = "FreeTDS"


def _odbc_driver_for_data_diff(connection: MssqlConnectionConfig) -> str:
    """The ODBC driver whose auth capability matches `connection.scheme`.

    data-diff is pyodbc-only, so a non-ODBC scheme still has to resolve to an ODBC
    driver. Only FreeTDS splits a `DOMAIN\\user` login and negotiates NTLM;
    msodbcsql offers it as a SQL login name, which SQL Server rejects with 18456
    (a backslash is illegal in a SQL login, so the account can only be a Windows
    one). pymssql is itself a FreeTDS binding, hence the mapping. pytds is
    SQL-auth-only, so msodbcsql matches it exactly - routing it to FreeTDS would
    let the diff authenticate more than metadata ingestion can. See issue #32582.

    `connection.driver` is read only under pyodbc: it is documented as pyodbc-only
    and otherwise sits at its schema default, so trusting it elsewhere would be a
    no-op for exactly the configuration this resolves.
    """
    scheme = connection.scheme or MssqlScheme.mssql_pytds
    if scheme.value == MssqlScheme.mssql_pyodbc.value:
        return connection.driver or DEFAULT_ODBC_DRIVER
    if scheme.value == MssqlScheme.mssql_pymssql.value:
        return FREETDS_ODBC_DRIVER
    return DEFAULT_ODBC_DRIVER


def _mssql_number(error: BaseException) -> int | None:
    """The SQL Server error number, wherever the driver puts it.

    ``Matchers.errno`` misses it: no supported driver leaves an ``int`` at
    ``args[0]``. pytds uses ``.number``/``.msg_no``, pymssql a ``(number, message)``
    tuple at ``args[0]``, pyodbc none at all.
    """
    for current in exception_chain(error):
        for attribute in ("number", "msg_no"):
            value = getattr(current, attribute, None)
            if isinstance(value, int):
                return value
        args = getattr(current, "args", ())
        if args and isinstance(args[0], tuple) and args[0] and isinstance(args[0][0], int):
            return args[0][0]
    return None


def _sqlserver_errno(*codes: int) -> Matcher:
    """Match a SQL Server error by number, across the cause chain."""
    wanted = frozenset(codes)
    return lambda error: _mssql_number(error) in wanted


# pytds folds a multi-message failure unevenly (tds_session.raise_db_exception):
# the text joins every message, but the number is the LAST message's only. So a
# number is keyable only when it arrives last (observed live, pinned by tests):
#   missing database [4060,18456]->18456 ; no VIEW SERVER STATE [300,297]->297 ;
#   bad password [18456] ; denied SELECT [229]. Hence no 4060/300 rule.
# Numbers: https://learn.microsoft.com/en-us/sql/relational-databases/errors-events/database-engine-events-and-errors
SQLSERVER_ERRORS = ErrorPack(
    # Precedes the login rules: 4060's joined text ends "Login failed", and its
    # number (18456) also points at auth - so on a non-English server this reads
    # as an auth failure, the only signal available.
    when(Matchers.contains("Cannot open database")).diagnose(
        "Database not found or not accessible",
        fix="Verify the configured database exists and the login is allowed to open it.",
    ),
    when(
        Matchers.any_of(
            _sqlserver_errno(18456),
            Matchers.contains("Login failed"),
        )
    ).diagnose(
        "Authentication failed",
        fix="Check the username and password, and that the login is allowed to connect.",
    ),
    # 297's text lacks "permission was denied", so its number is the only signal.
    when(
        Matchers.any_of(
            _sqlserver_errno(229, 297),
            Matchers.contains("permission was denied"),
        )
    ).diagnose(
        "Insufficient privileges",
        fix="Grant the login SELECT on the objects the failing step reads (and VIEW SERVER STATE for query history).",
    ),
    # Azure SQL DTU/vCore resource-governance throttling - not an auth or permission
    # error. Verified against Microsoft's own error catalog (Azure SQL troubleshooting
    # docs + a live `sys.messages` lookup): 10928 = per-database worker/request limit
    # reached, 10936 = the same for an elastic pool, 10929 = server too busy to admit
    # new requests for this database. pyodbc never exposes a number (see _mssql_number),
    # so it needs the text fallback like every other pyodbc-reachable rule here. The
    # reference URL in these messages has changed across SQL Server versions, so match
    # on the stable message body instead.
    when(
        Matchers.any_of(
            _sqlserver_errno(10928, 10929, 10936),
            Matchers.contains("limit for the database is"),
            Matchers.contains("limit for the elastic pool is"),
            Matchers.contains("is currently too busy to support requests"),
        )
    ).diagnose(
        "Azure SQL resource limit reached (throttled)",
        fix="The database's DTU/vCore limit was reached. Reduce concurrent load or scale up the "
        "Azure SQL database, then retry.",
    ),
)

MSSQL_ERRORS = SQLSERVER_ERRORS.including(NETWORK_ERRORS)


# A hung read otherwise stalls a workflow forever: pytds and pymssql default to
# no socket timeout at all and pyodbc to no query timeout, and the shared engine
# builder sets neither.
#
# The bound cannot be tighter than the longest read the product itself considers
# healthy. Every workflow builds its engine here - metadata, lineage, usage, the
# profiler and data quality all reach _get_client through get_ssl_connection -
# and the profiler's own default budget is 12 hours per table
# (databaseServiceProfilerPipeline.json timeoutSeconds), so anything shorter
# would fail profiling runs that are working as designed. What it does rule out
# is the wait that never ends, which is the failure this exists for; a dead
# pooled connection is caught far sooner by pre-ping. Tighten it per service
# with `timeout` in connectionArguments, which wins over this default.
DEFAULT_QUERY_TIMEOUT_SECONDS = 43200


def get_connection_url(connection: MssqlConnectionConfig) -> str:
    if uses_pyodbc(connection):
        return get_pyodbc_connection_url(connection)
    return get_connection_url_common(connection)


def uses_pyodbc(connection: MssqlConnectionConfig) -> bool:
    scheme = connection.scheme or MssqlScheme.mssql_pytds
    return scheme.value == MssqlScheme.mssql_pyodbc.value


def with_default_query_timeout(connection: MssqlConnectionConfig) -> MssqlConnectionConfig:
    """
    Bound the query timeout for the drivers that take it as a connect argument.

    pytds and pymssql both read ``timeout`` as the socket timeout applied to
    every read. pyodbc reads it as the *login* timeout instead, so its query
    timeout is set on the live connection by ``bound_pyodbc_query_timeout``.

    The bound belongs to the engine, not to the service: a workflow with
    storeServiceConnection on writes its connection back to the API
    (OMetaServiceMixin.get_create_service_from_source), so mutating the one it
    holds would persist a timeout the user never configured. Hence the copy.
    """
    if uses_pyodbc(connection):
        return connection
    connection = deepcopy(connection)
    connection.connectionArguments = connection.connectionArguments or init_empty_connection_arguments()
    if connection.connectionArguments.root is not None:
        connection.connectionArguments.root.setdefault("timeout", DEFAULT_QUERY_TIMEOUT_SECONDS)
    return connection


def configured_query_timeout(connection: MssqlConnectionConfig) -> int:
    """
    The query bound this service configured, falling back to the default.

    ``timeout`` is the only knob for this, and pyodbc spends it on the login, so
    without reading it back here a service that asked for a tighter bound would
    still run its queries against the default - the opposite of what setting it
    means. On pyodbc the one value therefore bounds both.
    """
    arguments = connection.connectionArguments.root if connection.connectionArguments else None
    configured = (arguments or {}).get("timeout")
    if isinstance(configured, (int, float)):
        return int(configured)
    return DEFAULT_QUERY_TIMEOUT_SECONDS


def bound_pyodbc_query_timeout(engine: Engine, timeout_seconds: int = DEFAULT_QUERY_TIMEOUT_SECONDS) -> None:
    """
    Bound pyodbc's query timeout, which is a connection attribute rather than a
    connect keyword, so it can only be set once the DBAPI connection exists.
    """

    def set_query_timeout(dbapi_connection: Any, _connection_record: Any) -> None:
        dbapi_connection.timeout = timeout_seconds

    listen(engine, "connect", set_query_timeout)


class MssqlChecks:
    """Test-connection checks for SQL Server (MSSQL)."""

    errors = MSSQL_ERRORS

    def __init__(
        self,
        db: Borrowed[Engine],
        get_databases_statement: str,
        query_history_table: str | None = None,
    ) -> None:
        self._db = db
        self.get_databases_statement = get_databases_statement
        self.query_history_table = query_history_table

    @check(DatabaseStep.CheckAccess)
    def check_access(self) -> Evidence:
        return ping(self._db.client)

    @check(DatabaseStep.GetDatabases)
    def get_databases(self) -> Evidence:
        return run_sql(
            self._db.client,
            self.get_databases_statement,
            lambda rows: enumerated(len(rows), "database", DEFAULT_SAMPLE_ROWS),
        )

    @check(DatabaseStep.GetSchemas)
    def get_schemas(self) -> Evidence:
        return list_schemas(self._db.client)

    @check(DatabaseStep.GetTables)
    def get_tables(self) -> Evidence:
        return self._probe_existence(MSSQL_TEST_GET_TABLES, "table", warn_on_empty=True)

    @check(DatabaseStep.GetViews)
    def get_views(self) -> Evidence:
        # An empty view list is normal, unlike an empty table list - stays silent
        # on empty.
        return self._probe_existence(MSSQL_TEST_GET_VIEWS, "view", warn_on_empty=False)

    def _probe_existence(self, statement: str, kind: str, warn_on_empty: bool) -> Evidence:
        """Whether the database has any user-created objects ``statement`` probes for.

        See ``MSSQL_TEST_GET_TABLES``/``MSSQL_TEST_GET_VIEWS`` for why the query
        is TOP 1, no ORDER BY, and filtered to ``is_ms_shipped = 0``.
        """
        empty_summary = f"no {kind}s visible"

        def summarize(rows: Sequence[object]) -> str:
            return empty_summary if not rows else f"{kind}s visible"

        evidence = run_sql(self._db.client, statement, summarize, max_rows=1)
        if not warn_on_empty or evidence.summary != empty_summary:
            return evidence
        return replace(
            evidence,
            caveat=Diagnosis(
                title=f"No {kind}s visible",
                remediation=f"Verify the login can see {kind}s (object permissions), or confirm the database is not empty.",
            ),
        )

    @check(DatabaseStep.GetQueries)
    def get_queries(self) -> Evidence:
        if self.query_history_table:
            query = MSSQL_TEST_GET_QUERIES_FROM_TABLE.format(query_history_table=self.query_history_table)
            return run_sql(self._db.client, query, lambda _: "query history accessible via the query history table")
        status = get_query_store_status(self._db.client)
        if status.enabled:
            query = MSSQL_TEST_GET_QUERIES_FROM_QUERY_STORE
            summary = "query history accessible via Query Store"
        else:
            query = MSSQL_TEST_GET_QUERIES
            summary = (
                "query history accessible via plan-cache DMVs (AG secondary)"
                if status.is_ag_secondary
                else "query history accessible via plan-cache DMVs"
            )
        return run_sql(self._db.client, query, lambda _: summary)


class MssqlConnection(BaseConnection[MssqlConnectionConfig, Engine]):
    def _get_client(self) -> Engine:
        engine = create_generic_db_connection(
            connection=with_default_query_timeout(self.service_connection),
            get_connection_url_fn=get_connection_url,
            get_connection_args_fn=get_connection_args_common,
            # A pooled connection the server has since dropped otherwise fails
            # the first query that borrows it, and MSSQL churns a fresh engine
            # per database when ingesting all of them.
            pool_pre_ping=True,
        )
        if uses_pyodbc(self.service_connection):
            bound_pyodbc_query_timeout(engine, configured_query_timeout(self.service_connection))
        self._on_close(engine.dispose)
        return engine

    def get_connection_dict(self) -> dict:
        """Return the connection parameters for data-diff.

        Preferred over a rendered SQLAlchemy URL because it bypasses URI parsing
        entirely: credentials reach data-diff verbatim, so usernames holding
        reserved characters need no encode/decode round trip (see #31124/#31134),
        and `odbc_driver` can carry the driver the URL has no room for.
        """
        connection = self.service_connection
        if not connection.hostPort:
            # `hostPort` is optional in the schema. Defaulting the host to "" would be
            # worse than refusing: ODBC reads a blank server as the local machine, so
            # the diff would quietly connect somewhere unintended. Falling back to a
            # rendered URL cannot work either - it raises a bare TypeError - and this
            # must stay outside (ValueError, AttributeError, NotImplementedError), or
            # BaseTableParameter._get_service_connection_config downgrades it to that
            # fallback and swallows the message.
            raise SourceConnectionException(
                "MSSQL connection has no hostPort configured, so the table diff has nothing "
                "to connect to. Set 'Host and Port' on the service connection."
            )

        host, _, port = connection.hostPort.partition(":")
        if port and not port.isdigit():
            # Same reasoning as above, from the other side: `int(port)` would raise
            # ValueError, which that fallback catches, so a typo'd port would drop
            # the diff back onto the URL path and take the derived ODBC driver with
            # it. Quietly defaulting to 1433 is no better - it connects somewhere
            # the user did not ask for.
            raise SourceConnectionException(
                f"MSSQL hostPort {connection.hostPort!r} has a non-numeric port, so the table "
                "diff cannot connect. Set 'Host and Port' to 'host:port', or to 'host' alone "
                f"to use the default {DEFAULT_SQL_SERVER_PORT}."
            )

        return {
            # connectionOptions used to ride along as query params on the rendered
            # URL and land in pyodbc's kwargs. This dict replaces that URL, so it
            # has to carry them or extra ODBC keywords stop applying to diffs. The
            # derived values below win: they are what makes domain auth work.
            **(get_connection_options_dict(connection) or {}),
            "driver": (connection.scheme or MssqlScheme.mssql_pytds).value,
            "host": host,
            "port": int(port) if port else DEFAULT_SQL_SERVER_PORT,
            "user": connection.username,
            "password": connection.password.get_secret_value() if connection.password else None,
            "database": connection.database,
            "odbc_driver": _odbc_driver_for_data_diff(connection),
        }

    def _get_databases_statement(self) -> str:
        if self.service_connection.ingestAllDatabases:
            return MSSQL_GET_DATABASE
        return MSSQL_GET_CURRENT_DATABASE

    def checks(self) -> ChecksProvider:
        return MssqlChecks(
            db=self.borrow(),
            get_databases_statement=self._get_databases_statement(),
            query_history_table=self.service_connection.queryHistoryTable,
        )
