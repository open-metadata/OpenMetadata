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
from metadata.ingestion.source.database.doris.lineage_utils import get_view_lineage_parser
from metadata.ingestion.source.database.doris.queries import DORIS_SQL_STATEMENT
from metadata.ingestion.source.database.doris.query_parser import DorisQueryParserSource
from metadata.ingestion.source.database.lineage_source import LineageSource
from metadata.utils.db_utils import ViewLineageParserFactory

NAME = r"(?:`(?:[^`]|``)*`|\w+)"
# The clauses of `INSERT (INTO | OVERWRITE TABLE) t [@branch(b)] [<partitions>] [WITH LABEL l] [(columns)] [[hints]]`
# before its query. SqlGlot fails on all but the column list and `PARTITION (...)`, and SqlFluff then reads no source
# or no target table, so the branch, the label of the load and the hints in brackets are dropped, and a temporary
# partition, `PARTITIONS (...)` and a partition named without parentheses are written as `PARTITION (...)`: with the
# partitions the stored statement still reads as a write to them, not to the whole table. A CTE named `label` is
# followed by AS. Only the INSERT itself is rewritten, not a CTE before it, the query or a CTAS.
INSERT_HEAD = re.compile(
    rf"\s*INSERT\s+(?:INTO|OVERWRITE\s+TABLE)\s+(?P<table>{NAME}(?:\s*\.\s*{NAME}){{0,2}})"
    rf"(?P<branch>\s*@\s*BRANCH\s*\(\s*{NAME}\s*\))?"
    rf"(?P<partition_clause>\s*(?P<temporary>TEMPORARY\s+)?(?P<keyword>PARTITIONS?)\s*"
    rf"(?:\((?P<partitions>[^()]*)\)|(?P<partition>{NAME})))?"
    rf"(?P<label>\s*WITH\s+LABEL\s+(?!AS\b){NAME})?"
    rf"(?P<columns>\s*\([^()]*\))?"
    rf"(?P<hints>\s*\[[^\[\]]*\])?",
    re.IGNORECASE,
)
# A comment before the statement. Comments are stepped over one at a time, as the Glue connector does: a repeated
# group whose body can also match the "*/" that ends it backtracks exponentially on a run of comments, which any
# user who can run an INSERT can write into the query log.
LEADING_COMMENT = re.compile(r"\s*(?:/\*.*?\*/|--[^\n]*)", re.DOTALL)
LEADING_CTE = re.compile(r"\s*WITH\b", re.IGNORECASE)
# What the search for the INSERT after a leading CTE steps over: strings, quoted names and comments, each up to its end
# or to the end of the statement, so that every character is read once, and parentheses, whose depth it counts
CTE_TOKEN = re.compile(
    r"'(?:[^'\\]|\\.)*(?:'|\Z)|\"(?:[^\"\\]|\\.)*(?:\"|\Z)|`[^`]*(?:`|\Z)|/\*.*?(?:\*/|\Z)|--[^\n]*|[()]|\bINSERT\b",
    re.IGNORECASE | re.DOTALL,
)
# `CREATE [OR REPLACE] VIEW` and `CREATE MATERIALIZED VIEW`. Their DDL matches the CTAS pattern when the name, a
# property or a comment holds "table"; view lineage reads their current definitions instead.
VIEW_DDL = re.compile(r"\s*CREATE\s+(?:OR\s+REPLACE\s+)?(?:MATERIALIZED\s+)?VIEW\b", re.IGNORECASE)


def statement_start(query: str) -> int:
    """Where the statement starts, after any comments"""
    position = 0
    while (comment := LEADING_COMMENT.match(query, position)) is not None:
        position = comment.end()
    return position


def insert_start(query: str) -> int | None:
    """Where the INSERT starts: after any comments and after a CTE that leads it, `WITH c AS (...) INSERT ...`"""
    start = statement_start(query)
    if LEADING_CTE.match(query, start) is None:
        return start
    depth = 0
    for token in CTE_TOKEN.finditer(query, start):
        if token.group() == "(":
            depth += 1
        elif token.group() == ")":
            depth -= 1
        elif depth == 0 and token.group().upper() == "INSERT":
            return token.start()
    return None


def parseable_statement(query: str) -> str:
    """The statement with the clauses of its INSERT that the parser cannot read dropped or rewritten"""
    start = insert_start(query)
    head = INSERT_HEAD.match(query, start) if start is not None else None
    if head is None:
        return query
    rewritten = query[: head.end("table")]
    if head["branch"]:
        rewritten += f" /* {head['branch'].strip()} */"
    if head["partition_clause"]:
        if head["temporary"] or head["partition"] or head["keyword"].upper() == "PARTITIONS":
            partitions = head["partition"] or head["partitions"].strip()
            rewritten += f"{' /* TEMPORARY */' if head['temporary'] else ''} PARTITION ({partitions})"
        else:
            rewritten += head["partition_clause"]
    return rewritten + (head["columns"] or "") + query[head.end() :]


def is_view_ddl(query: str) -> bool:
    """Whether the statement creates a view or a materialized view"""
    return VIEW_DDL.match(query, statement_start(query)) is not None


class DorisLineageSource(DorisQueryParserSource, LineageSource):
    """
    Implements the necessary methods to extract
    Database lineage from Doris Source
    """

    sql_stmt = DORIS_SQL_STATEMENT

    # Not filtered on is_internal: Doris marks a session internal for good once it runs SHOW TABLE STATUS
    # (ADR:2026-11-20-doris-usage-reads-the-audit-log-in-doris-time). Statistics collection writes with INSERT
    # from an internal session in __internal_schema. A CTAS can leave out AS. The DDL of views and materialized
    # views is dropped below.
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
            if is_view_ddl(table_query.query):
                continue
            yield table_query.model_copy(update={"query": parseable_statement(table_query.query)})

    def get_view_lineage_parser_factory(self) -> ViewLineageParserFactory | None:
        """Read the Doris view and materialized view DDL the MySQL dialect cannot parse"""
        return get_view_lineage_parser
