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
SQL Queries used during ingestion
"""

import textwrap

DATABRICKS_SQL_STATEMENT = textwrap.dedent(
    """
    SELECT
      statement_type AS query_type,
      statement_text AS query_text,
      executed_by AS user_name,
      start_time AS start_time,
      null AS database_name,
      null AS schema_name,
      end_time AS end_time,
      total_duration_ms/1000 AS duration
    from {query_history}
    WHERE statement_text NOT LIKE '/* {{"app": "OpenMetadata", %%}} */%%'
    AND statement_text NOT LIKE '/* {{"app": "dbt", %%}} */%%'
    AND start_time between to_timestamp('{start_time}') and to_timestamp('{end_time}')
    {filters}
    LIMIT {result_limit}
    """
)

DATABRICKS_VIEW_DEFINITIONS = textwrap.dedent(
    """
    select
        TABLE_NAME as view_name,
        TABLE_SCHEMA as schema,
        VIEW_DEFINITION as view_def
    from INFORMATION_SCHEMA.VIEWS WHERE VIEW_DEFINITION IS NOT NULL
    """
)

DATABRICKS_GET_TABLE_COMMENTS = "DESCRIBE TABLE EXTENDED {database_name}.{schema_name}.{table_name}"

DATABRICKS_GET_TABLE_DESCRIBE_JSON = "DESCRIBE TABLE EXTENDED {database_name}.{schema_name}.{table_name} AS JSON"

DATABRICKS_GET_COLUMN_TYPE = "DESCRIBE TABLE {database_name}.{schema_name}.{table_name} {column_name}"

DATABRICKS_GET_TABLE_TYPES = textwrap.dedent(
    """
    SELECT table_name, table_type, data_source_format
    FROM {database_name}.information_schema.tables
    WHERE table_schema = :schema_name
    """
)

DATABRICKS_GET_SCHEMA_COMMENTS = "DESCRIBE SCHEMA EXTENDED {database_name}.{schema_name}"

DATABRICKS_GET_CATALOGS = "SHOW CATALOGS"

DATABRICKS_GET_CATALOGS_TAGS = textwrap.dedent("""SELECT * FROM {database_name}.information_schema.catalog_tags;""")

DATABRICKS_GET_SCHEMA_TAGS = textwrap.dedent(
    """
    SELECT
        *
    FROM {database_name}.information_schema.schema_tags"""
)

DATABRICKS_GET_TABLE_TAGS = textwrap.dedent(
    """
    SELECT
        *
    FROM {database_name}.information_schema.table_tags
    """
)

DATABRICKS_GET_COLUMN_TAGS = textwrap.dedent(
    """
    SELECT
        *
    FROM {database_name}.information_schema.column_tags
    """
)

DATABRICKS_DDL = "SHOW CREATE TABLE {table_name}"

# Reads and writes per table and day, counted inside the workspace so only the counts
# leave it. One event can span several rows (one per source of a write), hence DISTINCT.
# Statements of the principal running the ingestion are left out, as its own metadata,
# profiler and sample reads would otherwise make every table look used.
# ADR:2026-12-21-databricks-usage-is-counted-from-table-lineage-without-query-text
DATABRICKS_TABLE_USAGE = textwrap.dedent(
    """
    SELECT table_full_name, usage_date, COUNT(DISTINCT event_id) AS usage_count
    FROM (
        SELECT source_table_full_name AS table_full_name, event_date AS usage_date, event_id, created_by
        FROM system.access.table_lineage
        WHERE event_date >= DATE'{start_date}' AND event_date < DATE'{end_date}'
            AND source_table_full_name IS NOT NULL
        UNION ALL
        SELECT target_table_full_name AS table_full_name, event_date AS usage_date, event_id, created_by
        FROM system.access.table_lineage
        WHERE event_date >= DATE'{start_date}' AND event_date < DATE'{end_date}'
            AND target_table_full_name IS NOT NULL
    ) AS usage_events
    WHERE created_by IS DISTINCT FROM current_user()
    GROUP BY table_full_name, usage_date
    ORDER BY table_full_name, usage_date
    """
)

DATABRICKS_GET_TABLE_LINEAGE = """
SELECT
    entity_id,
    source_table_full_name,
    target_table_full_name
FROM system.access.table_lineage
WHERE entity_type IN ('JOB', 'PIPELINE')
    AND event_time >= current_date() - INTERVAL {lookback_days} DAYS
    AND (source_table_full_name IS NOT NULL OR target_table_full_name IS NOT NULL)
GROUP BY entity_id, source_table_full_name, target_table_full_name
"""

DATABRICKS_GET_COLUMN_LINEAGE = """
SELECT
    entity_id,
    source_table_full_name,
    source_column_name,
    target_table_full_name,
    target_column_name
FROM system.access.column_lineage
WHERE entity_type IN ('JOB', 'PIPELINE')
    AND event_time >= current_date() - INTERVAL {lookback_days} DAYS
    AND source_table_full_name IS NOT NULL
    AND target_table_full_name IS NOT NULL
    AND source_column_name IS NOT NULL
    AND target_column_name IS NOT NULL
GROUP BY
    entity_id,
    source_table_full_name,
    source_column_name,
    target_table_full_name,
    target_column_name
"""

# Test connection queries
TEST_VIEW_DEFINITIONS = textwrap.dedent(
    """
    SELECT
        TABLE_NAME,
        TABLE_SCHEMA,
        VIEW_DEFINITION
    FROM INFORMATION_SCHEMA.VIEWS
    WHERE VIEW_DEFINITION IS NOT NULL
    LIMIT 1
    """
)

TEST_CATALOG_TAGS = textwrap.dedent(
    """
    SELECT COUNT(*) as count
    FROM `{database_name}`.information_schema.catalog_tags
    WHERE 1=0
    """
)

TEST_SCHEMA_TAGS = textwrap.dedent(
    """
    SELECT COUNT(*) as count
    FROM `{database_name}`.information_schema.schema_tags
    WHERE 1=0
    """
)

TEST_TABLE_TAGS = textwrap.dedent(
    """
    SELECT COUNT(*) as count
    FROM `{database_name}`.information_schema.table_tags
    WHERE 1=0
    """
)

TEST_COLUMN_TAGS = textwrap.dedent(
    """
    SELECT COUNT(*) as count
    FROM `{database_name}`.information_schema.column_tags
    WHERE 1=0
    """
)

TEST_TABLE_LINEAGE = textwrap.dedent(
    """
    SELECT COUNT(*) as count
    FROM system.access.table_lineage
    WHERE 1=0
    """
)

TEST_COLUMN_LINEAGE = textwrap.dedent(
    """
    SELECT COUNT(*) as count
    FROM system.access.column_lineage
    WHERE 1=0
    """
)

DATABRICKS_GET_ALL_SCHEMAS = """
SELECT catalog_name, schema_name FROM system.information_schema.schemata
"""
