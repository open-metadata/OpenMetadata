# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

"""MySQL query-log spec aligned with official MysqlQueryParserSource.

Official usage and lineage read ``mysql.general_log`` (column
``argument``, ``event_time``) by default, or ``mysql.slow_log``
(column ``sql_text``, ``start_time``) when the connection sets
``useSlowLogs``. ``queryHistoryTable`` overrides that default table
name. See official ``ingestion/src/metadata/ingestion/source/database/mysql/queries.py``
and ``query_parser.py``.
"""

from __future__ import annotations

import re
import textwrap
from typing import Any, Mapping

from smartmetadata_ingestion.connectors import mysql_common as mysql
from smartmetadata_ingestion.lineage.dialect import Dialect
from smartmetadata_ingestion.usage.query_log import (
    QueryLogSpec,
    register_query_log_spec,
    single_engine_provider,
)

# Identifier shape for a custom official queryHistoryTable
# (schema.table or table). Same role as other engines' injection guard.
_MYSQL_HISTORY_TABLE_PATTERN = re.compile(
    r"^[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)?$"
)

# Official MYSQL_SQL_STATEMENT. {query_statement_source} is the product
# QueryLogSpec placeholder for official {query_history_table}.
MYSQL_SQL_TEMPLATE = textwrap.dedent(
    """
SELECT
	NULL `database_name`,
	argument `query_text`,
	event_time `start_time`,
    NULL `end_time`,
	NULL `duration`,
	NULL `schema_name`,
    NULL `query_type`,
    NULL `user_name`,
    NULL `aborted`
FROM {query_statement_source}
WHERE command_type = 'Query'
    AND event_time between '{start_time}' and '{end_time}'
    AND argument NOT LIKE '/* {{"app": "OpenMetadata", %%}} */%%'
    AND argument NOT LIKE '/* {{"app": "dbt", %%}} */%%'
    {filters}
ORDER BY event_time desc
LIMIT {result_limit};
"""
)

# Official MYSQL_SQL_STATEMENT_SLOW_LOGS.
MYSQL_SLOW_LOG_SQL_TEMPLATE = textwrap.dedent(
    """
SELECT
	NULL `database_name`,
	sql_text `query_text`,
	start_time `start_time`,
    NULL `end_time`,
	NULL  `duration`,
	NULL `schema_name`,
    NULL `query_type`,
    NULL `user_name`,
    NULL `aborted`
FROM {query_statement_source}
WHERE start_time between '{start_time}' and '{end_time}'
    AND sql_text NOT LIKE '/* {{"app": "OpenMetadata", %%}} */%%'
    AND sql_text NOT LIKE '/* {{"app": "dbt", %%}} */%%'
    {filters}
ORDER BY start_time desc
LIMIT {result_limit};
"""
)

_HISTORY_KWARGS = dict(
    engine_key="mysql",
    dialect=Dialect.MYSQL,
    statement_source_key="queryHistoryTable",
    statement_source_pattern=_MYSQL_HISTORY_TABLE_PATTERN,
    # Official general_log / slow_log do not swap catalog segments.
    swapped_native_context=False,
)


def _spec(*, sql_template: str, statement_source_default: str) -> QueryLogSpec:
    return QueryLogSpec(
        sql_template=sql_template,
        statement_source_default=statement_source_default,
        **_HISTORY_KWARGS,
    )


MYSQL_QUERY_LOG_SPEC = register_query_log_spec(
    _spec(
        sql_template=MYSQL_SQL_TEMPLATE,
        statement_source_default="mysql.general_log",
    )
)

# Not registered under the same engine key (registration is 1:1).
# Selected at runtime when connection.useSlowLogs is true.
MYSQL_SLOW_LOG_SPEC = _spec(
    sql_template=MYSQL_SLOW_LOG_SQL_TEMPLATE,
    statement_source_default="mysql.slow_log",
)


def mysql_uses_slow_logs(connection: Mapping[str, Any] | None) -> bool:
    return bool((connection or {}).get("useSlowLogs"))


def mysql_query_log_spec_for_connection(
    connection: Mapping[str, Any] | None = None,
) -> QueryLogSpec:
    """Official query-parser branch: slow_log vs general_log."""
    if mysql_uses_slow_logs(connection):
        return MYSQL_SLOW_LOG_SPEC
    return MYSQL_QUERY_LOG_SPEC


mysql_engines = single_engine_provider


def mysql_connect_builder(connection: dict[str, Any]):
    """The MySQL connect factory, as a spec-module-level builder."""
    return mysql.mysql_connect(connection)
