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

# `INSERT INTO t [PARTITION ...] [WITH LABEL l] [(columns)] [[hints]] SELECT ...`: SqlGlot fails on the label of the
# load, on the hints in brackets and on the partitions written as `TEMPORARY PARTITION`, `PARTITIONS` or a name without
# parentheses, and SqlFluff then reads no source or no target table. `PARTITION (p1)` and `PARTITION (*)` parse and are
# kept. A CTE named `label` is followed by AS. The hints follow a space or the column list, unlike a bracket inside a
# quoted name.
LOAD_LABEL = re.compile(r"\bWITH\s+LABEL\s+(?!AS\b)(?:`[^`]*`|\w+)\s*", re.IGNORECASE)
INSERT_HINTS = re.compile(r"(?<=[\s)])\[\s*\w+(?:\s*,\s*\w+)*\s*\]\s*")
INSERT_PARTITIONS = re.compile(
    r"\b(?:TEMPORARY\s+PARTITIONS?|PARTITIONS)\s*(?:\([^)]*\)|`[^`]*`|\w+)\s*|\bPARTITION\s+(?!\()(?:`[^`]*`|\w+)\s*",
    re.IGNORECASE,
)
INSERT = re.compile(r"\s*INSERT\b", re.IGNORECASE)
FIRST_SELECT = re.compile(r"\bSELECT\b", re.IGNORECASE)
# A comment before the statement. Comments are stepped over one at a time, as the Glue connector does: a repeated
# group whose body can also match the "*/" that ends it backtracks exponentially on a run of comments, which any
# user who can run an INSERT can write into the query log.
LEADING_COMMENT = re.compile(r"\s*(?:/\*.*?\*/|--[^\n]*)", re.DOTALL)
# `CREATE [OR REPLACE] VIEW` and `CREATE MATERIALIZED VIEW`. Their DDL matches the CTAS pattern when the name, a
# property or a comment holds "table"; view lineage reads their current definitions instead.
VIEW_DDL = re.compile(r"\s*CREATE\s+(?:OR\s+REPLACE\s+)?(?:MATERIALIZED\s+)?VIEW\b", re.IGNORECASE)


def statement_start(query: str) -> int:
    """Where the statement starts, after any comments"""
    position = 0
    while (comment := LEADING_COMMENT.match(query, position)) is not None:
        position = comment.end()
    return position


def parseable_statement(query: str) -> str:
    """The statement without the clauses before its query that the parser cannot read: the label of the load, the
    hints in brackets and, in an INSERT, the partitions written in the forms above"""
    start = statement_start(query)
    select = FIRST_SELECT.search(query, start)
    head_end = select.start() if select else len(query)
    head = INSERT_HINTS.sub("", LOAD_LABEL.sub("", query[start:head_end], count=1), count=1)
    if INSERT.match(query, start):
        head = INSERT_PARTITIONS.sub("", head, count=1)
    return query[:start] + head + query[head_end:]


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
    # from an internal session in __internal_schema. The DDL of views and materialized views is dropped below.
    filters = """AND stmt_type IN ('INSERT', 'CREATE')
  AND NOT (is_internal = 1 AND db = '__internal_schema')
  AND (
    LOWER(stmt) LIKE '%%insert%%into%%select%%'
    OR LOWER(stmt) LIKE '%%insert%%overwrite%%select%%'
    OR LOWER(stmt) LIKE '%%create%%table%%as%%select%%'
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
