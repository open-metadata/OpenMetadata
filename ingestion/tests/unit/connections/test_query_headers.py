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
Query header injection for SQL Server, Azure SQL and Microsoft Fabric.
"""

from functools import partial

import pytest

from metadata.generated.schema.entity.services.connections.database.azureSQLConnection import (
    AzureSQLConnection,
)
from metadata.generated.schema.entity.services.connections.database.microsoftFabricConnection import (
    MicrosoftFabricConnection,
)
from metadata.generated.schema.entity.services.connections.database.mssqlConnection import (
    MssqlConnection,
)
from metadata.ingestion.connections.builders import create_generic_db_connection
from metadata.ingestion.connections.headers import (
    inject_inline_query_header,
    inject_query_header_by_conn,
)
from metadata.ingestion.source.database.mssql.queries import (
    MSSQL_GET_FOREIGN_KEY,
    MSSQL_GET_STORED_PROCEDURE_QUERIES,
    MSSQL_SQL_STATEMENT,
    MSSQL_SQL_STATEMENT_CURRENT_DB,
    MSSQL_SQL_STATEMENT_FROM_QUERY_STORE,
)

HEADER_START = '/* {"app": "OpenMetadata"'


def text_before_header(statement: str) -> str:
    return statement[: statement.index(HEADER_START)]


class TestInlineQueryHeader:
    """The header must land inside the statement, never ahead of its first token.

    A header that precedes the first token is batch preamble, which SQL Server
    does not keep in ``sys.query_store_query_text``.
    """

    @pytest.mark.parametrize(
        "statement",
        [
            "SELECT 1 AS a FROM sales.orders",
            "\nSELECT TOP 2 name FROM sys.databases",
            "\n SELECT name FROM sys.schemas",
            "\n\t  SELECT name FROM sys.schemas",
            "WITH x AS (SELECT 1 AS c) SELECT c FROM x",
            "(SELECT 1 AS a) UNION (SELECT 2)",
            "EXEC [my_catalog]..sp_addextendedproperty 'MS_Description'",
            "SET TRANSACTION ISOLATION LEVEL READ COMMITTED",
            "IF EXISTS (SELECT 1 FROM sys.tables) SELECT 1 AS a",
            "COMMIT",
            MSSQL_GET_FOREIGN_KEY,
            MSSQL_SQL_STATEMENT_FROM_QUERY_STORE,
        ],
    )
    def test_header_lands_inside_the_statement(self, statement):
        injected = inject_inline_query_header(statement)

        assert HEADER_START in injected
        assert text_before_header(injected).strip(), "header is ahead of the first token"

    def test_first_token_is_preserved_verbatim(self):
        injected = inject_inline_query_header("WITH x AS (SELECT 1 AS c) SELECT c FROM x")

        assert injected.startswith("WITH ")
        assert injected.endswith(" x AS (SELECT 1 AS c) SELECT c FROM x")

    def test_leading_whitespace_is_preserved(self):
        injected = inject_inline_query_header("\n  SELECT 1 AS a")

        assert injected.startswith("\n  SELECT ")

    def test_header_never_lands_inside_a_string_literal(self):
        """``SELECT'a b'`` has no space after the keyword.

        Anchoring on the first whitespace-delimited token splits the literal and
        the statement comes back with the header as part of its value.
        """
        injected = inject_inline_query_header("SELECT'a b' AS c")

        assert "'a b'" in injected, "header split the string literal"
        assert HEADER_START in injected

    @pytest.mark.parametrize(
        ("statement", "expected_prefix"),
        [
            ("/* dbt */ SELECT 1 AS a", "/* dbt */ SELECT "),
            ("-- note\nSELECT 1 AS a", "-- note\nSELECT "),
            ("--note\nSELECT 1 AS a", "--note\nSELECT "),
            ("/* one */ /* two */ SELECT 1 AS a", "/* one */ /* two */ SELECT "),
            ("/* outer /* inner */ */ SELECT 1 AS a", "/* outer /* inner */ */ SELECT "),
            # the inner */ closes only the nested comment; anchoring there would leave
            # the header inside the outer one, which Query Store drops
            (
                "/* outer /* inner */ AND condition */ SELECT 1 AS a",
                "/* outer /* inner */ AND condition */ SELECT ",
            ),
            ("-- note\n/* block */\nSELECT 1 AS a", "-- note\n/* block */\nSELECT "),
        ],
    )
    def test_leading_comments_are_skipped_not_used_as_the_anchor(self, statement, expected_prefix):
        """A header buried in the user's own comment is dropped along with it."""
        injected = inject_inline_query_header(statement)

        assert injected.startswith(expected_prefix + HEADER_START[:2])
        assert HEADER_START in injected[len(expected_prefix) :], "header landed inside the leading comment"

    def test_comment_only_statement_is_left_alone(self):
        assert inject_inline_query_header("-- nothing to run") == "-- nothing to run"

    def test_unterminated_block_comment_is_left_alone(self):
        statement = "/* never closed SELECT 1 AS a"

        assert inject_inline_query_header(statement) == statement

    def test_blank_statement_is_left_alone(self):
        assert inject_inline_query_header("   ") == "   "

    @pytest.mark.parametrize(
        "connection",
        [
            MssqlConnection(username="u", hostPort="h:1433", database="d"),
            AzureSQLConnection(username="u", hostPort="h:1433", database="d"),
            MicrosoftFabricConnection(hostPort="h", tenantId="t", clientId="c", authType={"clientSecret": "s"}),
        ],
        ids=["mssql", "azuresql", "microsoftfabric"],
    )
    def test_sql_server_family_connections_dispatch_to_the_inline_header(self, connection):
        statement, _ = inject_query_header_by_conn(connection, None, None, "SELECT 1 AS a", None, None, False)

        assert statement.startswith("SELECT " + HEADER_START)

    def test_a_fabric_engine_attaches_the_header(self):
        """supportsQueryComment on the Fabric connection is what makes the engine tag its statements at all"""
        connection = MicrosoftFabricConnection(hostPort="h", tenantId="t", clientId="c", authType={"clientSecret": "s"})
        engine = create_generic_db_connection(connection, lambda _: "sqlite://", lambda _: {})

        taggers = [
            listener
            for listener in engine.dispatch.before_cursor_execute
            if isinstance(listener, partial) and listener.func is inject_query_header_by_conn
        ]

        assert len(taggers) == 1
        prepared_connection = taggers[0].args[0]
        assert prepared_connection is not connection
        assert prepared_connection == connection
        connection.supportsQueryComment = False
        statement, _ = taggers[0](None, None, "SELECT 1 AS a", None, None, False)
        assert statement.startswith("SELECT " + HEADER_START)
        engine.dispose()


class TestQueryStoreFilter:
    """The usage/lineage filters must not anchor the header at position 0.

    ``sp_executesql`` puts the parameter declarations in front of the statement,
    so an anchored pattern misses every parameterised query.
    """

    @pytest.mark.parametrize(
        "query",
        [
            MSSQL_SQL_STATEMENT,
            MSSQL_SQL_STATEMENT_CURRENT_DB,
            MSSQL_SQL_STATEMENT_FROM_QUERY_STORE,
            MSSQL_GET_STORED_PROCEDURE_QUERIES,
        ],
    )
    def test_no_filter_anchors_the_header_at_position_zero(self, query):
        assert "NOT LIKE '/*" not in query
        assert query.count("""NOT LIKE '%%/* {{"app":""") == 2
