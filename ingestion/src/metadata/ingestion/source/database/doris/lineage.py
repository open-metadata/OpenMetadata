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
from the statements in `__internal_schema.audit_log` that write a table from a query
(ADR:2026-11-28-doris-query-lineage-reads-the-statements-that-write-a-table)
"""

import re
from collections.abc import Iterator

from metadata.generated.schema.type.tableQuery import TableQuery
from metadata.ingestion.source.database.doris.lineage_utils import get_view_lineage_parser
from metadata.ingestion.source.database.doris.queries import DORIS_SQL_STATEMENT
from metadata.ingestion.source.database.doris.query_parser import DorisQueryParserSource
from metadata.ingestion.source.database.lineage_source import LineageSource
from metadata.utils.db_utils import ViewLineageParserFactory

# `INSERT INTO t [PARTITION (...)] WITH LABEL l [(columns)] SELECT ...`: SqlGlot fails on the label of the load
# and SqlFluff then reads no source table. A CTE named `label` is followed by AS.
LOAD_LABEL = re.compile(r"\bWITH\s+LABEL\s+(?!AS\b)(?:`[^`]*`|\w+)\s*", re.IGNORECASE)
FIRST_SELECT = re.compile(r"\bSELECT\b", re.IGNORECASE)
# `CREATE [OR REPLACE] VIEW` and `CREATE MATERIALIZED VIEW`, after any comments. Their DDL matches the CTAS pattern
# when the name, a property or a comment holds "table"; view lineage reads their current definitions instead.
VIEW_DDL = re.compile(
    r"(?:\s|/\*.*?\*/|--[^\n]*\n)*CREATE\s+(?:OR\s+REPLACE\s+)?(?:MATERIALIZED\s+)?VIEW\b",
    re.IGNORECASE | re.DOTALL,
)


def remove_load_label(query: str) -> str:
    """The statement without the label that names its load; the label sits before the query"""
    select = FIRST_SELECT.search(query)
    head_end = select.start() if select else len(query)
    return LOAD_LABEL.sub("", query[:head_end], count=1) + query[head_end:]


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
        """View lineage alone does not read the query log"""
        if getattr(self.source_config, "processQueryLineage", False):
            super().prepare()

    def query_lineage_producer(self) -> Iterator[TableQuery]:
        for table_query in super().query_lineage_producer():
            if VIEW_DDL.match(table_query.query):
                continue
            yield table_query.model_copy(update={"query": remove_load_label(table_query.query)})

    def get_view_lineage_parser_factory(self) -> ViewLineageParserFactory | None:
        """Read the Doris view and materialized view DDL the MySQL dialect cannot parse"""
        return get_view_lineage_parser
