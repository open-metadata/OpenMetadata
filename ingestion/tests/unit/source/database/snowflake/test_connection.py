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
"""Unit tests for Snowflake test-connection checks and error classification.

Cover the wiring (steps resolve to checks, the network pack is folded in, nothing
connects at construction) and the error-pack mapping (each scenario classifies to
the intended diagnosis).
"""

from unittest.mock import MagicMock, patch

import pytest
from snowflake.connector.errorcode import (
    ER_FAILED_TO_CONNECT_TO_DB,
    ER_HTTP_GENERAL_ERROR,
)
from snowflake.connector.errors import ForbiddenError

from metadata.core.connections.lifetime import Borrowed
from metadata.core.connections.test_connection import Evidence
from metadata.core.connections.test_connection.check import CheckError, collect_checks
from metadata.core.connections.test_connection.checks.database import (
    DatabaseStep,
)
from metadata.core.connections.test_connection.network import NetworkUnreachableError
from metadata.core.connections.test_connection.scope import ProbeScope
from metadata.generated.schema.entity.services.connections.database.snowflakeConnection import (
    SnowflakeConnection as SnowflakeConnectionConfig,
)
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import (
    DatabaseServiceMetadataPipeline,
)
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.ingestion.source.connections import get_connection
from metadata.ingestion.source.database.snowflake.connection import (
    SNOWFLAKE_ERRORS,
    SNOWFLAKE_PORT,
    SnowflakeChecks,
    SnowflakeConnection,
)


def _config(**overrides) -> SnowflakeConnectionConfig:
    base = {"username": "user", "account": "ue18849.us-east-2.aws", "warehouse": "wh"}
    base.update(overrides)
    return SnowflakeConnectionConfig(**base)


def _owned_client(config: SnowflakeConnectionConfig):
    return SnowflakeConnection(config).client


@pytest.mark.parametrize(
    "query_tag,connection_arguments,expected_tag",
    [
        (
            "dedicated",
            {
                "session_parameters": {
                    "QUERY_TAG": "low-level",
                    "STATEMENT_TIMEOUT_IN_SECONDS": 60,
                }
            },
            "dedicated",
        ),
        (None, {"session_parameters": {"QUERY_TAG": "low-level"}}, "low-level"),
    ],
)
@pytest.mark.parametrize("build_client", [_owned_client, get_connection], ids=["owner", "generic-entrypoint"])
def test_query_tag_is_passed_to_every_driver_connection_without_mutating_config(
    query_tag,
    connection_arguments,
    expected_tag,
    build_client,
):
    config = _config(queryTag=query_tag, connectionArguments=connection_arguments)
    configured_arguments = config.connectionArguments.model_copy(deep=True)
    engine = MagicMock()

    with patch(
        "metadata.ingestion.source.database.snowflake.connection.create_generic_db_connection",
        return_value=engine,
    ) as build_engine:
        assert build_client(config) is engine

    connect_args = build_engine.call_args.kwargs["get_connection_args_fn"](config)
    assert connect_args["session_parameters"]["QUERY_TAG"] == expected_tag
    if query_tag:
        assert connect_args["session_parameters"]["STATEMENT_TIMEOUT_IN_SECONDS"] == 60
    assert config.connectionArguments == configured_arguments


def test_absent_query_tag_does_not_create_session_parameters():
    config = _config()
    engine = MagicMock()

    with patch(
        "metadata.ingestion.source.database.snowflake.connection.create_generic_db_connection",
        return_value=engine,
    ) as build_engine:
        owner = SnowflakeConnection(config)
        assert owner.client is engine

    connect_args = build_engine.call_args.kwargs["get_connection_args_fn"](config)
    assert "session_parameters" not in connect_args
    assert config.connectionArguments is None


class _SnowflakeError(Exception):
    """Mirror a snowflake.connector error: the code lives on ``.errno`` (not in
    ``args[0]`` as for PyMySQL), the message is the first arg."""

    def __init__(self, message: str = "", errno: int | None = None) -> None:
        super().__init__(message)
        self.errno = errno


class _SqlAlchemyError(Exception):
    """Mirror ``sqlalchemy.exc.DBAPIError``: wraps the driver error on ``.orig``."""

    def __init__(self, orig: Exception) -> None:
        super().__init__(str(orig))
        self.orig = orig


def test_auth_failure_errno_is_classified():
    error = _SqlAlchemyError(_SnowflakeError("250001 (08001): Failed to connect to DB", errno=250001))
    assert SNOWFLAKE_ERRORS.classify(error).title == "Authentication failed"


def test_auth_failure_message_is_classified():
    error = _SqlAlchemyError(_SnowflakeError("Incorrect username or password were specified."))
    assert SNOWFLAKE_ERRORS.classify(error).title == "Authentication failed"


def _bad_account_error() -> ForbiddenError:
    """A login-endpoint 403, reproducing snowflake/connector/auth/_auth.py's
    `except ForbiddenError` re-raise verbatim (message + errno)."""
    return ForbiddenError(
        msg=(
            "Failed to connect to DB. Verify the account name is correct: "
            "nope99999.us-east-1.snowflakecomputing.com:443. 403 Forbidden: "
            "post nope99999.us-east-1.snowflakecomputing.com:443/session/v1/login-request"
        ),
        errno=ER_FAILED_TO_CONNECT_TO_DB,
        sqlstate="08001",
    )


def test_a_login_endpoint_403_is_classified():
    assert (
        SNOWFLAKE_ERRORS.classify(_SqlAlchemyError(_bad_account_error())).title
        == "Snowflake rejected the login endpoint request"
    )


def test_the_bad_account_errno_is_not_290404():
    """Pins why the rule is keyed on the message: 290404 appears nowhere in the
    connector, and this path's errno is 540001 only because ForbiddenError.__init__
    adds ER_HTTP_GENERAL_ERROR to the errno it is passed."""
    error = _bad_account_error()
    assert error.errno != 290404
    assert error.errno == ER_HTTP_GENERAL_ERROR + ER_FAILED_TO_CONNECT_TO_DB == 540001


def test_a_login_endpoint_403_is_not_read_as_a_generic_auth_failure():
    """The 403 path carries errno 540001, not the overloaded 250001, but the
    message rule must still win regardless of ordering."""
    assert SNOWFLAKE_ERRORS.classify(_SqlAlchemyError(_bad_account_error())).title != "Authentication failed"


def test_mfa_required_beats_generic_auth():
    # errno 250001 alone would read as "Authentication failed"; the MFA message is
    # ordered first so the user gets an actionable, specific diagnosis.
    error = _SqlAlchemyError(
        _SnowflakeError(
            "Failed to connect to DB: acc.snowflakecomputing.com:443. "
            "Multi-factor authentication is required for this account. Log in to Snowsight to enroll.",
            errno=250001,
        )
    )
    assert SNOWFLAKE_ERRORS.classify(error).title == "Multi-factor authentication required"


def test_missing_role_beats_generic_auth():
    # A missing role also raises errno 250001; match the role-specific token first.
    error = _SqlAlchemyError(
        _SnowflakeError(
            "Failed to connect to DB: acc.snowflakecomputing.com:443. Role 'NO_SUCH_ROLE' specified in the "
            "connect string is not granted to this user, or is not permitted for the credentials being used.",
            errno=250001,
        )
    )
    assert SNOWFLAKE_ERRORS.classify(error).title == "Role not granted"


def test_account_usage_denied_is_classified():
    error = _SqlAlchemyError(
        _SnowflakeError(
            "Object 'SNOWFLAKE.ACCOUNT_USAGE.QUERY_HISTORY' does not exist or not authorized.",
            errno=2003,
        )
    )
    assert SNOWFLAKE_ERRORS.classify(error).title == "Account usage not accessible"


def test_account_usage_denied_wins_over_generic_object_not_found():
    # The same message also matches the generic "does not exist or not authorized"
    # rule; the account_usage rule is ordered first so the sharper diagnosis wins.
    error = _SnowflakeError(
        "SQL compilation error: Object 'SNOWFLAKE.ACCOUNT_USAGE.ACCESS_HISTORY' does not exist or not authorized.",
        errno=2003,
    )
    assert SNOWFLAKE_ERRORS.classify(error).title != "Object not found"


def test_account_usage_denial_honors_custom_schema():
    # The pack is built from the configured accountUsageSchema, so a denial on a
    # custom schema is still diagnosed as an account_usage gap - not "Object not found".
    schema = "MYDB.MY_USAGE"
    checks = SnowflakeChecks(db=Borrowed.of(MagicMock()), service_connection=_config(accountUsageSchema=schema))
    error = _SnowflakeError("Object 'MYDB.MY_USAGE.QUERY_HISTORY' does not exist or not authorized.", errno=2003)
    assert checks.errors.classify(error).title == "Account usage not accessible"
    # the default pack, keyed on snowflake.account_usage, does not recognize the custom schema
    assert SNOWFLAKE_ERRORS.classify(error).title == "Object not found"


def test_insufficient_privileges_is_classified():
    error = _SnowflakeError("SQL access control error: Insufficient privileges to operate on schema 'PUBLIC'")
    assert SNOWFLAKE_ERRORS.classify(error).title == "Insufficient privileges"


def test_object_not_found_errno_is_classified():
    error = _SqlAlchemyError(_SnowflakeError("Database 'NOPE' does not exist or not authorized.", errno=2003))
    assert SNOWFLAKE_ERRORS.classify(error).title == "Object not found"


def test_missing_database_use_is_classified():
    # USE DATABASE on a missing DB -> errno 2043 with a different message
    # ("Object does not exist, or operation cannot be performed") than the 2003 form.
    error = _SqlAlchemyError(
        _SnowflakeError(
            "SQL compilation error:\nObject does not exist, or operation cannot be performed.",
            errno=2043,
        )
    )
    assert SNOWFLAKE_ERRORS.classify(error).title == "Object not found"


def test_no_active_warehouse_is_classified():
    error = _SnowflakeError("No active warehouse selected in the current session.")
    assert SNOWFLAKE_ERRORS.classify(error).title == "No active warehouse"


def test_unknown_error_returns_no_diagnosis():
    error = _SqlAlchemyError(_SnowflakeError("something unexpected", errno=99999))
    assert SNOWFLAKE_ERRORS.classify(error) is None


def test_network_errors_classify_through_including():
    error = NetworkUnreachableError("acc.snowflakecomputing.com:443 is not reachable")
    error.__cause__ = TimeoutError("timed out")
    assert SNOWFLAKE_ERRORS.classify(error).title == "Connection timed out"


def _fake_run_sql(returned_rows):
    def fake(client, statement, summarize, *args, **kwargs):
        return Evidence(summary=summarize(returned_rows), command="cmd")

    return fake


@pytest.mark.parametrize(
    ("step", "noun"),
    [
        (DatabaseStep.GetDatabases, "database"),
        (DatabaseStep.GetSchemas, "schema"),
        (DatabaseStep.GetTables, "table"),
        (DatabaseStep.GetViews, "view"),
        (DatabaseStep.GetStreams, "stream"),
    ],
)
def test_each_listing_step_reports_its_own_noun(step, noun):
    # Each check hardcodes its noun, so bind them through the check itself: the
    # shared summarizer's own tests cannot catch a transposed one.
    checks = SnowflakeChecks(db=Borrowed.of(MagicMock()), service_connection=_config(database="MYDB"))
    with patch(
        "metadata.ingestion.source.database.snowflake.connection.run_sql",
        side_effect=_fake_run_sql([object()] * 3),
    ):
        evidence = collect_checks(checks)[step]()
    assert evidence.summary == f"3 {noun}s enumerated"


def test_get_tables_warns_when_no_user_tables():
    # Empty probe (INFORMATION_SCHEMA filtered out) -> passing step with a caveat,
    # which the runner records as a Warning.
    checks = SnowflakeChecks(db=Borrowed.of(MagicMock()), service_connection=_config(database="MYDB"))
    with patch(
        "metadata.ingestion.source.database.snowflake.connection.run_sql",
        side_effect=_fake_run_sql([]),
    ):
        evidence = checks.get_tables()
    assert evidence.summary == "no tables enumerated"
    assert evidence.caveat is not None
    assert evidence.caveat.title == "No tables visible in database 'MYDB'"
    assert "privileges" in evidence.caveat.remediation.lower()


def test_get_tables_has_no_caveat_when_tables_exist():
    checks = SnowflakeChecks(db=Borrowed.of(MagicMock()), service_connection=_config(database="MYDB"))
    with patch(
        "metadata.ingestion.source.database.snowflake.connection.run_sql",
        side_effect=_fake_run_sql([object(), object()]),
    ):
        evidence = checks.get_tables()
    assert evidence.summary == "2 tables enumerated"
    assert evidence.caveat is None


def test_table_and_view_probes_exclude_information_schema():
    from metadata.ingestion.source.database.snowflake.queries import (
        SNOWFLAKE_TEST_GET_TABLES,
        SNOWFLAKE_TEST_GET_VIEWS,
    )

    for query in (SNOWFLAKE_TEST_GET_TABLES, SNOWFLAKE_TEST_GET_VIEWS):
        assert "INFORMATION_SCHEMA" in query
        assert "LIMIT 100" in query


def test_checks_cover_exactly_the_wired_steps():
    checks = SnowflakeChecks(db=Borrowed.of(MagicMock()), service_connection=_config())
    collected = collect_checks(checks)
    assert set(collected.keys()) == {
        DatabaseStep.CheckAccess,
        DatabaseStep.GetDatabases,
        DatabaseStep.GetSchemas,
        DatabaseStep.GetTables,
        DatabaseStep.GetViews,
        DatabaseStep.GetStreams,
        DatabaseStep.GetTags,
        DatabaseStep.GetQueries,
        DatabaseStep.GetAccessHistory,
    }


def test_get_access_history_is_wired():
    # ACCESS_HISTORY is the default lineage source; its probe is the GetAccessHistory step.
    checks = SnowflakeChecks(db=Borrowed.of(MagicMock()), service_connection=_config())
    assert DatabaseStep.GetAccessHistory in collect_checks(checks)


def test_construction_touches_no_network():
    # Regression for gotcha #2: building the provider must not connect or resolve a
    # database - that would run before the gate and bypass the preflight.
    client = MagicMock()
    SnowflakeChecks(db=Borrowed.of(client), service_connection=_config())
    client.connect.assert_not_called()
    client.execute.assert_not_called()


def test_check_access_probes_account_host_and_reports_network_failure():
    # check_access -> tcp_probe(<account>.snowflakecomputing.com, 443); a probe
    # failure is wrapped as a CheckError whose cause classifies via the network
    # pack. tcp_probe is stubbed so the test is deterministic and fast.
    checks = SnowflakeChecks(db=Borrowed.of(MagicMock()), service_connection=_config(account="acc"))
    probe_error = NetworkUnreachableError("acc.snowflakecomputing.com:443 is not reachable")
    probe_error.__cause__ = TimeoutError("timed out")
    with (
        patch(
            "metadata.core.connections.test_connection.network.tcp_probe",
            side_effect=probe_error,
        ) as mock_probe,
        pytest.raises(CheckError) as exc,
    ):
        checks.check_access()
    mock_probe.assert_called_once_with("acc.snowflakecomputing.com", SNOWFLAKE_PORT)
    assert exc.value.cause is probe_error
    assert SNOWFLAKE_ERRORS.classify(exc.value.cause).title == "Connection timed out"


def test_check_access_prefers_explicit_connection_argument_host():
    # A proxy / load balancer / PrivateLink endpoint set as connectionArguments
    # host is what the driver dials, so the gate probe must target it - not the
    # synthesized public account host (which may be unreachable for that deployment).
    checks = SnowflakeChecks(
        db=Borrowed.of(MagicMock()),
        service_connection=_config(account="acc", connectionArguments={"host": "proxy.internal"}),
    )
    probe_error = NetworkUnreachableError("proxy.internal:443 is not reachable")
    with (
        patch(
            "metadata.core.connections.test_connection.network.tcp_probe",
            side_effect=probe_error,
        ) as mock_probe,
        pytest.raises(CheckError),
    ):
        checks.check_access()
    mock_probe.assert_called_once_with("proxy.internal", SNOWFLAKE_PORT)


def test_check_access_honors_explicit_connection_argument_port():
    # A custom host may listen on a non-443 port; the preflight must probe that
    # port, not the default 443, or it false-gates the whole connection test.
    checks = SnowflakeChecks(
        db=Borrowed.of(MagicMock()),
        service_connection=_config(account="acc", connectionArguments={"host": "proxy.internal", "port": 8443}),
    )
    with (
        patch(
            "metadata.core.connections.test_connection.network.tcp_probe",
            side_effect=NetworkUnreachableError("proxy.internal:8443 is not reachable"),
        ) as mock_probe,
        pytest.raises(CheckError),
    ):
        checks.check_access()
    mock_probe.assert_called_once_with("proxy.internal", 8443)


def test_get_schemas_runs_show_schemas_with_command_and_count():
    # GetSchemas goes through run_sql (like the other probes), so it reports the
    # database-scoped SHOW SCHEMAS command and a counted summary - and a failure
    # would surface as a CheckError carrying that command.
    checks = SnowflakeChecks(db=Borrowed.of(MagicMock()), service_connection=_config(database="MYDB"))
    captured = {}

    def fake(client, statement, summarize, *args, **kwargs):
        captured["statement"] = statement
        return Evidence(summary=summarize([object(), object()]), command=statement)

    with patch("metadata.ingestion.source.database.snowflake.connection.run_sql", side_effect=fake):
        evidence = checks.get_schemas()
    assert 'SHOW SCHEMAS IN DATABASE "MYDB"' in captured["statement"]
    assert evidence.summary == "2 schemas enumerated"
    assert evidence.command == captured["statement"]


def test_account_usage_queries_built_lazily_not_at_construction():
    # The account_usage statements must be formatted inside their checks (behind
    # the gate), never at construction; constructing must not read the engine.
    client = MagicMock()
    checks = SnowflakeChecks(db=Borrowed.of(client), service_connection=_config(account="acc"))
    assert checks._engine_wrapper.database_name is None
    client.connect.assert_not_called()


@pytest.mark.parametrize(
    ("check_name", "view_name"),
    [
        ("get_tags", "tag_references"),
        ("get_queries", "query_history"),
        ("get_access_history", "ACCESS_HISTORY"),
    ],
)
def test_account_usage_checks_quote_configured_identifier(check_name, view_name):
    account_usage = 'GOVERNANCE."ACCOUNT_USAGE""; DROP TABLE secret; --"'
    checks = SnowflakeChecks(
        db=Borrowed.of(MagicMock()),
        service_connection=_config(accountUsageSchema=account_usage),
    )

    with patch(
        "metadata.ingestion.source.database.snowflake.connection.run_sql",
        return_value=Evidence(summary="ok", command="query"),
    ) as mock_run_sql:
        getattr(checks, check_name)()

    statement = mock_run_sql.call_args.args[1]
    assert f'"GOVERNANCE"."ACCOUNT_USAGE""; DROP TABLE secret; --".{view_name}' in statement
    assert account_usage not in statement


def test_no_client_side_timeout_is_imposed_by_default():
    """`network_timeout` doubles as a client-side cancel timer on every statement, so a
    default would kill queries that legitimately run longer than it, with `000604 (57014):
    SQL execution was cancelled by the client due to a timeout`. A `socket_timeout` default
    would only loosen the driver's own 60-second per-request read timeout."""
    engine = MagicMock()

    with patch(
        "metadata.ingestion.source.database.snowflake.connection.create_generic_db_connection",
        return_value=engine,
    ) as build_engine:
        assert SnowflakeConnection(_config()).client is engine

    connect_args = build_engine.call_args.kwargs["get_connection_args_fn"](_config())
    assert "network_timeout" not in connect_args
    assert "socket_timeout" not in connect_args


def test_user_supplied_timeouts_still_win():
    """A user who deliberately caps their statements keeps that cap."""
    config = _config(connectionArguments={"socket_timeout": 30, "network_timeout": 120})
    engine = MagicMock()

    with patch(
        "metadata.ingestion.source.database.snowflake.connection.create_generic_db_connection",
        return_value=engine,
    ) as build_engine:
        assert SnowflakeConnection(config).client is engine

    connect_args = build_engine.call_args.kwargs["get_connection_args_fn"](config)
    assert connect_args["socket_timeout"] == 30
    assert connect_args["network_timeout"] == 120


def _engine_listing(*names: str) -> MagicMock:
    """An engine whose SHOW DATABASES returns ``names`` in order."""
    engine = MagicMock()
    rows = []
    for name in names:
        row = MagicMock()
        row.name = name
        rows.append(row)
    engine.connect.return_value.__enter__.return_value.execute.return_value.all.return_value = rows
    return engine


def test_probe_database_is_the_first_the_pipeline_filter_keeps():
    # The connection's own pattern keeps RESTRICTED; the run's pipeline pattern does not.
    config = _config(databaseFilterPattern=FilterPattern(includes=["^RESTRICTED$"]))
    scope = ProbeScope.of_pipeline(
        DatabaseServiceMetadataPipeline(databaseFilterPattern=FilterPattern(includes=["^SALES$"])), "svc"
    )
    checks = SnowflakeChecks(
        db=Borrowed.of(_engine_listing("RESTRICTED", "SALES")), service_connection=config, scope=scope
    )

    assert checks._database() == "SALES"


def test_probe_database_uses_the_connection_filter_for_a_standalone_test():
    config = _config(databaseFilterPattern=FilterPattern(excludes=["^SNOWFLAKE"]))
    checks = SnowflakeChecks(
        db=Borrowed.of(_engine_listing("SNOWFLAKE_SAMPLE_DATA", "SALES")), service_connection=config
    )

    assert checks._database() == "SALES"


def test_probe_database_matches_fully_qualified_names_with_use_fqn_for_filtering():
    pipeline = DatabaseServiceMetadataPipeline(
        useFqnForFiltering=True, databaseFilterPattern=FilterPattern(includes=[r"^svc\.SALES$"])
    )
    checks = SnowflakeChecks(
        db=Borrowed.of(_engine_listing("HR", "SALES")),
        service_connection=_config(),
        scope=ProbeScope.of_pipeline(pipeline, "svc"),
    )

    assert checks._database() == "SALES"


def test_configured_database_bypasses_the_database_filter_as_ingestion_does():
    engine = _engine_listing("SALES")
    scope = ProbeScope(database=FilterPattern(excludes=["^MYDB$"]))
    checks = SnowflakeChecks(db=Borrowed.of(engine), service_connection=_config(database="MYDB"), scope=scope)

    assert checks._database() == "MYDB"
    engine.connect.assert_not_called()


@pytest.mark.parametrize(
    "step", [DatabaseStep.GetSchemas, DatabaseStep.GetTables, DatabaseStep.GetViews, DatabaseStep.GetStreams]
)
def test_a_filter_that_keeps_no_database_is_a_caveat_not_a_query_against_none(step):
    engine = _engine_listing("HR")
    scope = ProbeScope(database=FilterPattern(includes=["^SALES$"]))
    checks = SnowflakeChecks(db=Borrowed.of(engine), service_connection=_config(), scope=scope)

    with patch("metadata.ingestion.source.database.snowflake.connection.run_sql") as run_sql:
        evidence = collect_checks(checks)[step]()

    assert evidence.caveat.title == "Filters keep no database"
    run_sql.assert_not_called()


def test_snowflake_checks_probe_with_the_scope_the_ingestion_run_set():
    connection = SnowflakeConnection(_config())
    scope = ProbeScope(database=FilterPattern(includes=["^SALES$"]))
    connection.scope_to(scope)

    assert connection.checks()._scope == scope
