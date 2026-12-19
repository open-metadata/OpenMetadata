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
Doris lineage module: view lineage from the definitions of views and materialized views, query lineage
from the `INSERT ... SELECT` and `CREATE TABLE ... AS SELECT` statements in `__internal_schema.audit_log`
(ADR:2026-11-28-doris-query-lineage-reads-insert-select-and-ctas)
"""

import re
from collections.abc import Iterator

from metadata.generated.schema.type.tableQuery import TableQuery
from metadata.ingestion.connections.headers import executable_start, past_block_comment
from metadata.ingestion.source.database.doris.lineage_utils import get_view_lineage_parser
from metadata.ingestion.source.database.doris.queries import DORIS_SQL_STATEMENT
from metadata.ingestion.source.database.doris.query_parser import DorisQueryParserSource
from metadata.ingestion.source.database.lineage_source import LineageSource
from metadata.utils.db_utils import ViewLineageParserFactory

NAME = r"(?:`(?:[^`]|``)*`|\w+)"
# The clauses between the table of an INSERT and its query, of which SqlGlot reads only the column list and
# `PARTITION (...)` (ADR:2026-11-28-doris-query-lineage-reads-insert-select-and-ctas). A CTE named `label` is followed
# by AS; the column list is a list of names, unlike a query in parentheses.
INSERT_HEAD = re.compile(
    rf"INSERT\s+(?:INTO|OVERWRITE\s+TABLE)\s+(?P<table>{NAME}(?:\s*\.\s*{NAME}){{0,2}})"
    rf"(?P<branch>\s*@\s*BRANCH\s*\(\s*{NAME}\s*\))?"
    rf"(?P<partition_clause>\s*(?P<temporary>TEMPORARY\s+)?(?P<keyword>PARTITIONS?)\s*"
    rf"(?:\((?P<partitions>[^()]*)\)|(?P<partition>{NAME})))?"
    rf"(?P<label>\s*WITH\s+LABEL\s+(?!AS\b){NAME})?"
    rf"(?P<columns>\s*\(\s*{NAME}(?:\s*,\s*{NAME})*\s*\))?"
    rf"(?P<hints>\s*\[[^\[\]]*\])?",
    re.IGNORECASE,
)
LEADING_CTE = re.compile(r"WITH\b", re.IGNORECASE)
# What the search for the INSERT after a leading CTE steps over, and the parentheses whose depth it counts. Each token
# ends at the end of the statement at the latest, so the search reads every character once; a block comment, which
# nests in Doris, is stepped over from its opening.
CTE_TOKEN = re.compile(
    r"'(?:[^'\\]|\\(?:.|\Z))*(?:'|\Z)|\"(?:[^\"\\]|\\(?:.|\Z))*(?:\"|\Z)|`[^`]*(?:`|\Z)|/\*|--[^\n]*|[()]|\bINSERT\b",
    re.IGNORECASE | re.DOTALL,
)
# DDL that the text conditions take for a CTAS but that is no query lineage: a view or a materialized view, whose
# current definition view lineage reads, when a name, a property or a comment holds "table"; and `CREATE TABLE ...
# LIKE`, which copies no rows, when a name holds "select".
NOT_QUERY_LINEAGE = re.compile(
    r"CREATE\s+(?:OR\s+REPLACE\s+)?(?:MATERIALIZED\s+)?VIEW\b"
    rf"|CREATE\s+(?:(?:EXTERNAL|TEMPORARY)\s+)?TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?{NAME}(?:\s*\.\s*{NAME}){{0,2}}\s+LIKE\b",
    re.IGNORECASE,
)


def leading_cte(query: str, start: int) -> int | None:
    """Where the INSERT that a CTE leads, `WITH c AS (...) INSERT ...`, starts"""
    cte = LEADING_CTE.match(query, start)
    if cte is None:
        return None
    depth, position = 0, cte.end()
    while (token := CTE_TOKEN.search(query, position)) is not None:
        position = token.end()
        if token.group() == "/*":
            comment_end = past_block_comment(query, token.start())
            if comment_end is None:
                return None
            position = comment_end
        elif token.group() == "(":
            depth += 1
        elif token.group() == ")":
            depth -= 1
        elif depth == 0 and token.group().upper() == "INSERT":
            return token.start()
    return None


def parseable_statement(query: str) -> str:
    """The statement with the clauses of its INSERT that the parser cannot read dropped or rewritten, and with a CTE
    that leads the INSERT moved in front of its query, where SqlGlot follows the columns through it"""
    start = executable_start(query)
    if start is None:
        return query
    insert = leading_cte(query, start)
    head = INSERT_HEAD.match(query, start if insert is None else insert)
    if head is None:
        return query
    clauses = query[head.start() : head.end("table")]
    if head["branch"]:
        clauses += f" /* {head['branch'].strip()} */"
    if head["partition_clause"]:
        if head["temporary"] or head["partition"] or head["keyword"].upper() == "PARTITIONS":
            partitions = head["partition"] or head["partitions"].strip()
            clauses += f"{' /* TEMPORARY */' if head['temporary'] else ''} PARTITION ({partitions})"
        else:
            clauses += head["partition_clause"]
    clauses += head["columns"] or ""
    if insert is None:
        return query[:start] + clauses + query[head.end() :]
    # The CTE keeps the newline that ends a comment after it
    return query[:start] + clauses + " " + query[start:insert].rstrip(" \t") + query[head.end() :]


def is_not_query_lineage(query: str) -> bool:
    """Whether the statement creates a view, a materialized view or a table LIKE another"""
    start = executable_start(query)
    return start is not None and NOT_QUERY_LINEAGE.match(query, start) is not None


class DorisLineageSource(DorisQueryParserSource, LineageSource):
    """
    Implements the necessary methods to extract
    Database lineage from Doris Source
    """

    sql_stmt = DORIS_SQL_STATEMENT

    # Not filtered on is_internal: Doris marks a session internal for good once it runs SHOW TABLE STATUS
    # (ADR:2026-11-20-doris-usage-reads-the-audit-log-in-doris-time). Statistics collection writes with INSERT
    # from an internal session in __internal_schema. A CTAS can leave out AS. The DDL the text conditions take
    # for a CTAS but that is no query lineage is dropped below.
    filters = """AND stmt_type IN ('INSERT', 'CREATE')
  AND NOT (is_internal = 1 AND db = '__internal_schema')
  AND (
    LOWER(stmt) LIKE '%%insert%%into%%select%%'
    OR LOWER(stmt) LIKE '%%insert%%overwrite%%select%%'
    OR LOWER(stmt) LIKE '%%create%%table%%select%%'
  )"""

    def prepare(self):
        """Probe the query log for query lineage only: view lineage alone records no warning about it"""
        if getattr(self.source_config, "processQueryLineage", False):
            super().prepare()

    def query_lineage_producer(self) -> Iterator[TableQuery]:
        for table_query in super().query_lineage_producer():
            if is_not_query_lineage(table_query.query):
                continue
            yield table_query.model_copy(update={"query": parseable_statement(table_query.query)})

    def get_view_lineage_parser_factory(self) -> ViewLineageParserFactory | None:
        """Read the Doris view and materialized view DDL the MySQL dialect cannot parse"""
        return get_view_lineage_parser
