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

UNITY_CATALOG_GET_CATALOGS_TAGS = """
SELECT * FROM `{database}`.information_schema.catalog_tags;
"""

UNITY_CATALOG_GET_ALL_SCHEMA_TAGS = """
SELECT * FROM `{database}`.information_schema.schema_tags;
"""

UNITY_CATALOG_GET_ALL_TABLE_TAGS = """
SELECT * FROM `{database}`.information_schema.table_tags WHERE schema_name = '{schema}';
"""

UNITY_CATALOG_GET_ALL_TABLE_COLUMNS_TAGS = """
SELECT * FROM `{database}`.information_schema.column_tags WHERE schema_name = '{schema}';
"""

UNITY_CATALOG_GET_TABLE_DDL = "SHOW CREATE TABLE `{database}`.`{schema}`.`{table}`"

UNITY_CATALOG_NATIVE_LINEAGE = textwrap.dedent(
    """
    WITH table_edges AS (
        SELECT
            source_table_full_name,
            source_path,
            target_table_full_name,
            target_path
        FROM system.access.table_lineage
        WHERE event_date >= current_date() - INTERVAL {query_log_duration} DAYS
            AND event_time >= current_date() - INTERVAL {query_log_duration} DAYS
            AND (source_table_full_name IS NOT NULL OR source_path IS NOT NULL)
            AND (target_table_full_name IS NOT NULL OR target_path IS NOT NULL)
            {target_filter}
        GROUP BY source_table_full_name, source_path, target_table_full_name, target_path
    ),
    column_edges AS (
        SELECT
            source_table_full_name,
            source_path,
            target_table_full_name,
            target_path,
            to_json(collect_set(struct(source_column_name AS source, target_column_name AS target)))
                AS column_pairs
        FROM system.access.column_lineage
        WHERE event_date >= current_date() - INTERVAL {query_log_duration} DAYS
            AND event_time >= current_date() - INTERVAL {query_log_duration} DAYS
            AND (source_table_full_name IS NOT NULL OR source_path IS NOT NULL)
            AND (target_table_full_name IS NOT NULL OR target_path IS NOT NULL)
            AND source_column_name IS NOT NULL
            AND target_column_name IS NOT NULL
            {target_filter}
        GROUP BY source_table_full_name, source_path, target_table_full_name, target_path
    )
    SELECT
        table_edges.source_table_full_name,
        table_edges.source_path,
        table_edges.target_table_full_name,
        table_edges.target_path,
        column_edges.column_pairs
    FROM table_edges
    LEFT JOIN column_edges
        ON table_edges.source_table_full_name <=> column_edges.source_table_full_name
        AND table_edges.source_path <=> column_edges.source_path
        AND table_edges.target_table_full_name <=> column_edges.target_table_full_name
        AND table_edges.target_path <=> column_edges.target_path
    ORDER BY table_edges.target_table_full_name, table_edges.target_path
    """
)

UNITY_CATALOG_NATIVE_LINEAGE_TARGET_BY_PATH = "AND target_table_full_name IS NULL"


def escape_string_literal(value: str) -> str:
    """Make a value safe to interpolate between single quotes. Databricks escapes with a backslash, not ''."""
    return value.replace("\\", "\\\\").replace("'", "\\'")


def native_lineage_target_in_catalog(catalog: str) -> str:
    """Scope native lineage to the edges that end in one catalog."""
    return f"AND target_table_catalog = '{escape_string_literal(catalog)}'"


def unity_catalog_native_lineage_query(query_log_duration: int, target_filter: str = "") -> str:
    """
    Table edges and their column mappings, in one query. No statement text is read.

    Column mappings are aggregated into a JSON array per edge so the second result set
    they used to arrive in is no longer needed.

    Ordered by target so the rows of one target arrive together and the reader can emit
    them and move on, instead of holding every edge of the catalog to group them.

    `target_filter` narrows both system tables to the edges of one read, see
    `native_lineage_target_in_catalog`.
    """
    return UNITY_CATALOG_NATIVE_LINEAGE.format(query_log_duration=query_log_duration, target_filter=target_filter)


UNITY_CATALOG_EXTERNAL_TABLES = textwrap.dedent(
    """
    SELECT
        table_catalog,
        table_schema,
        table_name,
        storage_path
    FROM system.information_schema.tables
    WHERE table_type = 'EXTERNAL'
        AND storage_path IS NOT NULL
    """
)

UNITY_CATALOG_GET_CHANGED_TABLES = textwrap.dedent(
    """
    SELECT
        table_schema,
        table_name
    FROM `{catalog}`.information_schema.tables
    WHERE last_altered >= timestamp_millis({start_timestamp})
    """
)

UNITY_CATALOG_GET_DELETED_TABLES = textwrap.dedent(
    """
    SELECT DISTINCT request_params.full_name_arg AS table_full_name
    FROM system.access.audit
    WHERE service_name = 'unityCatalog'
        AND action_name = 'deleteTable'
        AND event_date >= date(timestamp_millis({start_timestamp}))
        AND event_time >= timestamp_millis({start_timestamp})
        AND substring_index(request_params.full_name_arg, '.', 1) = '{catalog}'
    """
)

UNITY_CATALOG_TEST_TABLE_LINEAGE = textwrap.dedent(
    """
    SELECT COUNT(*) as count
    FROM system.access.table_lineage
    WHERE 1=0
    """
)

UNITY_CATALOG_TEST_COLUMN_LINEAGE = textwrap.dedent(
    """
    SELECT COUNT(*) as count
    FROM system.access.column_lineage
    WHERE 1=0
    """
)

UNITY_CATALOG_TABLE_CONSTRAINTS = textwrap.dedent(
    """
    SELECT DISTINCT table_catalog, table_schema, table_name
    FROM system.information_schema.table_constraints
    WHERE 1=1
    """
)

UNITY_CATALOG_GET_ALL_SCHEMAS = """
SELECT catalog_name, schema_name FROM system.information_schema.schemata
"""


def escape_identifier(identifier: str) -> str:
    """Make an identifier safe to interpolate between the backticks below."""
    return identifier.replace("`", "``")


UNITY_CATALOG_GET_VIEW_DEFINITIONS_IN_CATALOG = textwrap.dedent(
    """
    SELECT
        TABLE_SCHEMA,
        TABLE_NAME,
        VIEW_DEFINITION
    FROM `{database_name}`.INFORMATION_SCHEMA.VIEWS
    WHERE VIEW_DEFINITION IS NOT NULL
    """
)

UNITY_CATALOG_GET_METRIC_VIEWS_IN_CATALOG = textwrap.dedent(
    """
    SELECT
        TABLE_SCHEMA,
        TABLE_NAME
    FROM `{database_name}`.INFORMATION_SCHEMA.TABLES
    WHERE TABLE_TYPE = 'METRIC_VIEW'
    """
)

# The only place a metric view's YAML survives in full: the SDK's ``TableInfo`` and
# ``information_schema`` both hand back a copy stripped of the ``comment``,
# ``synonyms`` and ``format`` entries the body declares.
UNITY_CATALOG_DESCRIBE_TABLE_JSON = "DESCRIBE TABLE EXTENDED `{database_name}`.`{schema_name}`.`{table_name}` AS JSON"
