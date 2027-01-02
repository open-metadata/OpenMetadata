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

from dataclasses import replace
from typing import TYPE_CHECKING, Any
from urllib.parse import quote_plus

from cryptography.hazmat.backends import default_backend
from cryptography.hazmat.primitives import serialization
from pydantic import BaseModel
from sqlalchemy import text
from sqlalchemy.engine import Engine

from metadata.core.connections.test_connection import (
    Diagnosis,
    ErrorPack,
    Evidence,
    Matchers,
    check,
    when,
)
from metadata.core.connections.test_connection.check import CheckError
from metadata.core.connections.test_connection.checks.database import (
    DEFAULT_SAMPLE_ROWS,
    DatabaseStep,
    ping,
    run_sql,
)
from metadata.core.connections.test_connection.checks.summary import enumerated
from metadata.core.connections.test_connection.classifier import chain_text, exception_chain
from metadata.core.connections.test_connection.network import (
    NETWORK_ERRORS,
    probe_or_fail,
)
from metadata.generated.schema.entity.services.connections.database.snowflakeConnection import (
    SnowflakeConnection as SnowflakeConnectionConfig,
)
from metadata.ingestion.connections.builders import (
    create_generic_db_connection,
    get_connection_args_common,
    get_connection_options_dict,
)
from metadata.ingestion.connections.connection import BaseConnection
from metadata.ingestion.models.custom_pydantic import _CustomSecretStr
from metadata.ingestion.source.database.snowflake.identifiers import (
    DEFAULT_ACCOUNT_USAGE_SCHEMA,
    quote_account_usage_schema,
    quote_identifier,
)
from metadata.ingestion.source.database.snowflake.queries import (
    SNOWFLAKE_ACCESS_HISTORY_PROBE,
    SNOWFLAKE_GET_DATABASES,
    SNOWFLAKE_TEST_CURRENT_WAREHOUSE,
    SNOWFLAKE_TEST_FETCH_TAG,
    SNOWFLAKE_TEST_GET_QUERIES,
    SNOWFLAKE_TEST_GET_SCHEMAS,
    SNOWFLAKE_TEST_GET_STREAMS,
    SNOWFLAKE_TEST_GET_TABLES,
    SNOWFLAKE_TEST_GET_VIEWS,
)
from metadata.utils.credentials import normalize_pem_string
from metadata.utils.filters import filter_by_database
from metadata.utils.logger import ingestion_logger

if TYPE_CHECKING:
    from collections.abc import Sequence

    from sqlalchemy.engine import Row

    from metadata.core.connections.lifetime import Borrowed
    from metadata.core.connections.test_connection import ChecksProvider
    from metadata.core.connections.test_connection.classifier import Matcher

logger = ingestion_logger()

# The Snowflake driver connects to ``<account>.snowflakecomputing.com:443``; the
# SQLAlchemy URL only carries the bare account as its host, so the shared TCP
# preflight in ``ping`` cannot run (no port). CheckAccess folds in an explicit
# probe to this host:port instead.
SNOWFLAKE_HOST_SUFFIX = ".snowflakecomputing.com"
SNOWFLAKE_PORT = 443


class SnowflakeEngineWrapper(BaseModel):
    service_connection: SnowflakeConnectionConfig
    engine: Any
    database_name: str | None = None


def _init_database(engine_wrapper: SnowflakeEngineWrapper):
    """
    Initialize database
    """
    if not engine_wrapper.service_connection.database:
        if not engine_wrapper.database_name:
            with engine_wrapper.engine.connect() as conn:
                databases = conn.execute(text(SNOWFLAKE_GET_DATABASES)).all()
            for database in databases:
                if filter_by_database(
                    engine_wrapper.service_connection.databaseFilterPattern,
                    database.name,
                ):
                    continue

                engine_wrapper.database_name = database.name
                break
    else:
        engine_wrapper.database_name = engine_wrapper.service_connection.database


def probe_access_history_available(engine: Engine, account_usage_schema: str | None) -> bool:
    """
    Check whether the configured Snowflake role can read ACCOUNT_USAGE.ACCESS_HISTORY.

    Required for the ACCESS_HISTORY-based lineage path. Standard Edition accounts
    or roles without `IMPORTED PRIVILEGES ON DATABASE SNOWFLAKE` will fail this
    probe and the caller should fall back to the legacy parser path.

    Logs failures at INFO (not WARNING) — Standard Edition is a legitimate state.
    """
    try:
        with engine.connect() as conn:
            conn.execute(
                text(
                    SNOWFLAKE_ACCESS_HISTORY_PROBE.format(
                        account_usage=quote_account_usage_schema(account_usage_schema)
                    )
                )
            )
    except Exception as exc:
        logger.info(
            f"ACCESS_HISTORY probe failed (will fall back to legacy lineage path): {exc}. "
            f"Ensure the role has IMPORTED PRIVILEGES ON DATABASE SNOWFLAKE and the account is Enterprise+."
        )
        return False
    return True


def _sf_errno(*codes: int) -> Matcher:
    """Match a Snowflake driver error number.

    Unlike PyMySQL (which puts the code in ``args[0]``), the snowflake connector
    carries it on the exception's ``.errno`` attribute, with the original DBAPI
    error preserved by SQLAlchemy at ``.orig``. We walk both across the cause
    chain. Codes are the stable signal - message text varies."""
    wanted = frozenset(codes)

    def match(error: BaseException) -> bool:
        result = False
        for current in exception_chain(error):
            for candidate in (current, getattr(current, "orig", None)):
                code = getattr(candidate, "errno", None)
                if isinstance(code, int) and code in wanted:
                    result = True
        return result

    return match


def _account_usage_denied(account_usage_schema: str | None) -> Matcher:
    """Match a privilege/visibility failure on the ACCOUNT_USAGE share
    (query_history, access_history, tag_references) rather than a generic missing
    object.

    Keys on the *configured* ``accountUsageSchema`` token (default
    ``SNOWFLAKE.ACCOUNT_USAGE``) plus an access-denial marker, so the rule holds
    for any value the schema is set to - not just the default one."""
    token = (account_usage_schema or DEFAULT_ACCOUNT_USAGE_SCHEMA).lower()

    def match(error: BaseException) -> bool:
        text_chain = chain_text(error)
        return token in text_chain and ("not authorized" in text_chain or "does not exist" in text_chain)

    return match


def _snowflake_errors(account_usage_schema: str | None) -> ErrorPack:
    """Build the Snowflake error pack, baking the configured ACCOUNT_USAGE schema
    into the account_usage-denial rule.

    Rule order matters (first match wins). The connect-phase errno 250001 is
    overloaded - a bad password, a missing role, and an MFA requirement all raise
    it - so the specific message-token rules (MFA, role) are placed BEFORE the
    250001 catch-all. Bad host / port on a custom endpoint raise before the driver
    and are caught by the TCP preflight in CheckAccess via NETWORK_ERRORS; a wrong
    *account* is not - Snowflake's wildcard DNS resolves any
    ``<account>.snowflakecomputing.com`` and accepts TCP on 443, so it is only
    rejected at the HTTP login layer, handled here."""
    return ErrorPack(
        # Any login-endpoint 403 yields this message (snowflake _auth.py), so it
        # means "rejected at login" - proxy, IP allowlist, network policy too, per
        # the fix. Keyed on the message: this path's errno is an accidental 540001.
        when(Matchers.contains("verify the account name is correct")).diagnose(
            "Snowflake rejected the login endpoint request",
            fix="Snowflake answered 403 before authenticating. Most often the account identifier is "
            "wrong - use the one from your Snowflake URL (e.g. <org>-<account> or "
            "<locator>.<region>.<cloud>). If it is correct, check whether a network policy, IP "
            "allowlist, or proxy is blocking this host.",
        ),
        when(Matchers.contains("multi-factor authentication")).diagnose(
            "Multi-factor authentication required",
            fix="MFA is enforced on this user, and password login cannot satisfy the MFA prompt "
            "for a non-interactive ingestion. Switch the connection to key-pair authentication "
            "(set the Private Key field) or a Programmatic Access Token (put the PAT in the "
            "Password field); do not use the account password.",
        ),
        when(Matchers.contains("is not granted to this user")).diagnose(
            "Role not granted",
            fix="Grant the configured role to the user, or set a role the user already has "
            "(e.g. PUBLIC), so the connection can assume it.",
        ),
        when(
            Matchers.any_of(
                _sf_errno(250001),
                Matchers.contains("incorrect username or password"),
            )
        ).diagnose(
            "Authentication failed",
            fix="Check the username and password (or private key) and that the user is allowed to connect.",
        ),
        when(_account_usage_denied(account_usage_schema)).diagnose(
            "Account usage not accessible",
            fix="Grant the role IMPORTED PRIVILEGES ON DATABASE SNOWFLAKE (or SELECT on the "
            "snowflake.account_usage views) so query history, tags, and lineage can be read; "
            "otherwise usage and lineage won't be collected.",
        ),
        when(
            Matchers.any_of(
                Matchers.contains("insufficient privileges"),
                _sf_errno(3001),
            )
        ).diagnose(
            "Insufficient privileges",
            fix="Grant the role the privileges the failing step needs (USAGE on the database/schema "
            "and SELECT on its objects).",
        ),
        when(
            Matchers.any_of(
                _sf_errno(2003, 2043),
                Matchers.contains("object does not exist"),
                Matchers.contains("does not exist or not authorized"),
            )
        ).diagnose(
            "Object not found",
            fix="Verify the configured database, schema, warehouse, and role exist and the role is "
            "authorized to use them.",
        ),
        when(Matchers.contains("no active warehouse")).diagnose(
            "No active warehouse",
            fix="Set a valid warehouse on the connection - verify the name, since a missing, "
            "misspelled, or inaccessible warehouse all fail here - and ensure the role has USAGE "
            "on it, so queries have compute to run on.",
        ),
    ).including(NETWORK_ERRORS)


# Default pack, keyed on the default ACCOUNT_USAGE schema. Each connection builds
# its own from the configured ``accountUsageSchema`` (see ``SnowflakeChecks``).
SNOWFLAKE_ERRORS = _snowflake_errors(DEFAULT_ACCOUNT_USAGE_SCHEMA)


def _no_tables_caveat(database: str | None) -> Diagnosis:
    """Non-blocking advisory when GetTables saw no user tables.

    The probe filters out INFORMATION_SCHEMA, so an empty result is a real signal:
    the connection works but there is nothing to ingest. The step still passes;
    this surfaces it as a Warning. Mirrors the shared ``list_tables`` convention -
    tables (and schemas) warn when empty, an empty view/stream list stays silent."""
    scope = f"database '{database}'" if database else "the database"
    return Diagnosis(
        title=f"No tables visible in {scope}",
        remediation=f"Verify the role can see the tables (USAGE on the schema and object "
        f"privileges), or confirm {scope} actually contains tables.",
    )


def _user_objects(rows: Sequence[Row]) -> int:
    """SHOW VIEWS can list the database's own INFORMATION_SCHEMA views; count only
    the user's objects, as the information_schema probe it replaced did."""
    return sum(1 for row in rows if row.schema_name != "INFORMATION_SCHEMA")


def _snowflake_host(account: str) -> str:
    """The host the driver dials: the account with the Snowflake domain appended
    unless it is already a fully-qualified host."""
    if account.endswith(SNOWFLAKE_HOST_SUFFIX):
        return account
    return f"{account}{SNOWFLAKE_HOST_SUFFIX}"


class SnowflakeChecks:
    """Test-connection checks for Snowflake.

    The table/view/stream probes run database-scoped ``SHOW`` commands with a
    ``LIMIT`` (not the default inspector, whose unbounded ``SHOW`` is capped at
    10000 rows - issue #12798), scoped to a database resolved lazily through
    ``SnowflakeEngineWrapper`` so no network call happens before the gate.
    """

    def __init__(self, db: Borrowed[Engine], service_connection: SnowflakeConnectionConfig) -> None:
        self._db = db
        self.service_connection = service_connection
        self.errors = _snowflake_errors(service_connection.accountUsageSchema)
        self._wrapper: SnowflakeEngineWrapper | None = None

    @property
    def _engine_wrapper(self) -> SnowflakeEngineWrapper:
        """Built on first use: it holds the engine, and reading the borrow builds it."""
        if self._wrapper is None:
            self._wrapper = SnowflakeEngineWrapper(
                service_connection=self.service_connection,
                engine=self._db.client,
                database_name=None,
            )
        return self._wrapper

    def _database(self) -> str | None:
        """Resolve (and cache) the database to probe. Runs ``SHOW DATABASES`` only
        when none is configured; called from a check, never at construction."""
        _init_database(self._engine_wrapper)
        return self._engine_wrapper.database_name

    def _database_identifier(self) -> str:
        # A database that cannot be resolved still renders as a name Snowflake
        # rejects as "does not exist", which the error pack classifies.
        return quote_identifier(str(self._database()))

    def _require_warehouse(self) -> None:
        """Fail when the session has no warehouse. ``SHOW`` runs without one, but
        metadata ingestion queries information_schema, which needs one; a missing,
        misspelled or unauthorized warehouse does not fail the login, it only
        leaves the session without one."""
        warehouses: list[str | None] = []

        def summarize(rows: Sequence[Row]) -> str:
            warehouses.append(rows[0][0] if rows else None)
            return f"warehouse {warehouses[0]} active" if warehouses[0] else "no active warehouse"

        evidence = run_sql(self._db.client, SNOWFLAKE_TEST_CURRENT_WAREHOUSE, summarize)
        if not warehouses[0]:
            raise CheckError(RuntimeError("No active warehouse selected in the current session"), evidence)

    def _probe_target(self) -> tuple[str, int] | None:
        """The host:port the driver will actually dial. An explicit ``host`` in
        connectionArguments (a proxy, load balancer, or PrivateLink endpoint) wins
        over the synthesized account host, and its ``port`` override is honored too
        so a non-443 endpoint is not probed on the wrong port. ``None`` when neither
        a host override nor an account is set, which skips the preflight."""
        arguments = self.service_connection.connectionArguments
        overrides = arguments.root if arguments else None
        if overrides and overrides.get("host"):
            result = (str(overrides["host"]), int(overrides.get("port", SNOWFLAKE_PORT)))
        elif self.service_connection.account:
            result = (_snowflake_host(self.service_connection.account), SNOWFLAKE_PORT)
        else:
            result = None
        return result

    @check(DatabaseStep.CheckAccess)
    def check_access(self) -> Evidence:
        target = self._probe_target()
        if target:
            probe_or_fail(*target)
        return ping(self._db.client)

    @check(DatabaseStep.GetDatabases)
    def get_databases(self) -> Evidence:
        return run_sql(
            self._db.client,
            SNOWFLAKE_GET_DATABASES,
            lambda rows: enumerated(len(rows), "database", DEFAULT_SAMPLE_ROWS),
        )

    @check(DatabaseStep.GetSchemas)
    def get_schemas(self) -> Evidence:
        statement = SNOWFLAKE_TEST_GET_SCHEMAS.format(database_name=self._database())
        return run_sql(self._db.client, statement, lambda rows: enumerated(len(rows), "schema", DEFAULT_SAMPLE_ROWS))

    @check(DatabaseStep.GetTables)
    def get_tables(self) -> Evidence:
        self._require_warehouse()
        database = self._database()
        statement = SNOWFLAKE_TEST_GET_TABLES.format(database=self._database_identifier())
        counts: list[int] = []

        def summarize(rows: Sequence[Row]) -> str:
            counts.append(_user_objects(rows))
            return enumerated(counts[0], "table", DEFAULT_SAMPLE_ROWS)

        evidence = run_sql(self._db.client, statement, summarize)
        if not counts[0]:
            evidence = replace(evidence, caveat=_no_tables_caveat(database))
        return evidence

    @check(DatabaseStep.GetViews)
    def get_views(self) -> Evidence:
        statement = SNOWFLAKE_TEST_GET_VIEWS.format(database=self._database_identifier())
        return run_sql(
            self._db.client, statement, lambda rows: enumerated(_user_objects(rows), "view", DEFAULT_SAMPLE_ROWS)
        )

    @check(DatabaseStep.GetStreams)
    def get_streams(self) -> Evidence:
        statement = SNOWFLAKE_TEST_GET_STREAMS.format(database_name=self._database())
        return run_sql(self._db.client, statement, lambda rows: enumerated(len(rows), "stream", DEFAULT_SAMPLE_ROWS))

    @check(DatabaseStep.GetTags)
    def get_tags(self) -> Evidence:
        statement = SNOWFLAKE_TEST_FETCH_TAG.format(
            account_usage=quote_account_usage_schema(self.service_connection.accountUsageSchema)
        )
        return run_sql(self._db.client, statement, lambda _: "tags accessible")

    @check(DatabaseStep.GetQueries)
    def get_queries(self) -> Evidence:
        statement = SNOWFLAKE_TEST_GET_QUERIES.format(
            account_usage=quote_account_usage_schema(self.service_connection.accountUsageSchema)
        )
        return run_sql(self._db.client, statement, lambda _: "query history accessible")

    @check(DatabaseStep.GetAccessHistory)
    def get_access_history(self) -> Evidence:
        statement = SNOWFLAKE_ACCESS_HISTORY_PROBE.format(
            account_usage=quote_account_usage_schema(self.service_connection.accountUsageSchema)
        )
        return run_sql(self._db.client, statement, lambda _: "access history accessible")


class SnowflakeConnection(BaseConnection[SnowflakeConnectionConfig, Engine]):
    def _get_client(self) -> Engine:
        """
        Return the SQLAlchemy Engine for Snowflake.
        """
        engine = self.get_connection()
        self._on_close(engine.dispose)
        return engine

    @staticmethod
    def get_connection_url(connection: SnowflakeConnectionConfig) -> str:
        """
        Set the connection URL
        """

        url = f"{connection.scheme.value}://"

        if connection.username:
            url += f"{quote_plus(connection.username)}"
            if not connection.password:
                connection.password = _CustomSecretStr("")
            url += f":{quote_plus(connection.password.get_secret_value())}" if connection else ""
            url += "@"

        url += connection.account
        url += f"/{connection.database}" if connection.database else ""

        options = get_connection_options_dict(connection)
        if options:
            if not connection.database:
                url += "/"
            params = "&".join(f"{key}={quote_plus(value)}" for (key, value) in options.items() if value)
            url = f"{url}?{params}"
        options = {
            "account": connection.account,
            "warehouse": connection.warehouse,
            "role": connection.role,
        }
        params = "&".join(f"{key}={value}" for (key, value) in options.items() if value)
        if params:
            url = f"{url}?{params}"
        return url

    def _get_private_key(self, encoding: serialization.Encoding = serialization.Encoding.DER) -> bytes | None:
        connection = self.service_connection
        if connection.privateKey:
            snowflake_private_key_passphrase = (
                connection.snowflakePrivatekeyPassphrase.get_secret_value()
                if connection.snowflakePrivatekeyPassphrase
                else ""
            )

            if not snowflake_private_key_passphrase:
                logger.warning("Snowflake Private Key Passphrase not found, replacing it with empty string")

            encrypted_private_key = normalize_pem_string(connection.privateKey.get_secret_value())

            p_key = serialization.load_pem_private_key(
                bytes(
                    encrypted_private_key,
                    "utf-8",
                ),
                password=snowflake_private_key_passphrase.encode() or None,
                backend=default_backend(),
            )
            pkb = p_key.private_bytes(
                encoding=encoding,
                format=serialization.PrivateFormat.PKCS8,
                encryption_algorithm=serialization.NoEncryption(),
            )
            return pkb  # noqa: RET504
        return None

    def _get_client_session_keep_alive(self) -> bool | None:
        connection = self.service_connection
        if connection.clientSessionKeepAlive:
            return connection.clientSessionKeepAlive
        return None

    def get_connection(self) -> Engine:
        """
        Create connection
        """
        connection = self.service_connection
        connect_args = dict(get_connection_args_common(connection))

        if private_key := self._get_private_key():
            connect_args["private_key"] = private_key

        if keep_alive := self._get_client_session_keep_alive():
            connect_args["client_session_keep_alive"] = keep_alive

        # No client-side timeout is set on purpose. The driver arms `network_timeout`
        # as a cancel timer on every statement it executes, so any value kills a
        # query that legitimately runs longer, with `000604 (57014): SQL execution
        # was cancelled by the client due to a timeout`. A severed socket is already
        # bounded without it: when `socket_timeout` is unset the driver applies its
        # own 60-second read timeout to every request. Users who want a hard cap can
        # still pass either key in `connectionArguments`.

        session_parameters = dict(connect_args.get("session_parameters") or {})
        if connection.queryTag:
            session_parameters["QUERY_TAG"] = connection.queryTag
        if session_parameters:
            connect_args["session_parameters"] = session_parameters

        return create_generic_db_connection(
            connection=connection,
            get_connection_url_fn=self.get_connection_url,
            get_connection_args_fn=lambda _: connect_args,
        )

    def checks(self) -> ChecksProvider:
        return SnowflakeChecks(
            db=self.borrow(),
            service_connection=self.service_connection,
        )
