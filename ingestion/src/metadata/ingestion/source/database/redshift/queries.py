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

from metadata.ingestion.source.database.redshift.models import RedshiftInstanceType

# Not able to use SYS_QUERY_HISTORY here. Few users not getting any results
REDSHIFT_SQL_STATEMENT = textwrap.dedent(
    """
  WITH
  queries AS (
    SELECT *
      FROM pg_catalog.stl_query
     WHERE userid > 1
          {filters}
          -- Filter out all automated & cursor queries
          AND label NOT IN ('maintenance', 'metrics', 'health')
          AND querytxt NOT LIKE '/* {{"app": "OpenMetadata", %%}} */%%'
          AND querytxt NOT LIKE '/* {{"app": "dbt", %%}} */%%'
          AND aborted = 0
          AND starttime >= '{start_time}'
          AND starttime < '{end_time}'
          LIMIT {result_limit}
  ),
  deduped_querytext AS (
    -- Sometimes rows are duplicated, causing LISTAGG to fail in the full_queries CTE.
    SELECT DISTINCT qt.*
    FROM pg_catalog.stl_querytext AS qt
        INNER JOIN queries AS q
            ON qt.query = q.query
  ),
  full_queries AS (
    SELECT
          query,
          LISTAGG(CASE WHEN LEN(RTRIM(text)) = 0 THEN text ELSE RTRIM(text) END, '')
            WITHIN GROUP (ORDER BY sequence) AS query_text
      FROM deduped_querytext
      WHERE sequence < 327  -- each chunk contains up to 200, RS has a maximum str length of 65535.
    GROUP BY query
  ),
  raw_scans AS (
    -- We have one row per table per slice so we need to get rid of the dupes
    SELECT distinct query, tbl
      FROM pg_catalog.stl_scan
  ),
  scans AS (
    SELECT DISTINCT
      query,
      sti.database AS database_name,
      sti.schema AS schema_name
      FROM raw_scans AS s
          INNER JOIN pg_catalog.svv_table_info AS sti
            ON (s.tbl)::oid = sti.table_id
  )
  SELECT DISTINCT
        q.userid,
        s.query AS query_id,
        RTRIM(u.usename) AS user_name,
        fq.query_text,
        s.database_name,
        s.schema_name,
        q.starttime AS start_time,
        q.endtime AS end_time,
        datediff(millisecond,q.starttime,q.endtime) AS duration,
        q.aborted AS aborted
    FROM queries AS q
        LEFT JOIN scans AS s
          ON s.query = q.query
        INNER JOIN full_queries AS fq
          ON q.query = fq.query
        INNER JOIN pg_catalog.pg_user AS u
          ON q.userid = u.usesysid
    ORDER BY q.endtime DESC
"""
)


REDSHIFT_SERVERLESS_SQL_STATEMENT = textwrap.dedent(
    """
WITH queries AS (
    -- Limit applied here (not outer query) to prevent LISTAGG exceeding 65KB limit in full_queries CTE
    -- Order by start_time DESC to prioritize recent queries for lineage
    SELECT *
    FROM SYS_QUERY_HISTORY
    WHERE user_id > 1
        {filters}
        -- Filter out all automated & cursor queries
        AND LOWER(query_label) NOT IN ('maintenance', 'metrics', 'health')
        AND query_text NOT LIKE '/* {{"app": "OpenMetadata", %%}} */%%'
        AND query_text NOT LIKE '/* {{"app": "dbt", %%}} */%%'
        AND LOWER(status) = 'success'
        AND start_time >= '{start_time}'
        AND start_time < '{end_time}'
    ORDER BY start_time DESC
    LIMIT {result_limit}
),
deduped_querytext AS (
    -- Sometimes rows are duplicated, causing LISTAGG to fail in the full_queries CTE.
    SELECT DISTINCT
        qt.*
    FROM SYS_QUERY_TEXT AS qt
        INNER JOIN queries AS q
            ON qt.query_id = q.query_id
),
full_queries AS (
    SELECT
        query_id,
        LISTAGG(CASE WHEN LEN(RTRIM(text)) = 0 THEN text ELSE RTRIM(text) END, '')
            WITHIN GROUP (ORDER BY sequence) AS query_text
    FROM deduped_querytext
    WHERE sequence < 327  -- each chunk contains up to 200, RS has a maximum str length of 65535.
    GROUP BY query_id
),
query_detail AS (
    SELECT DISTINCT
        query_id,
        COALESCE(SPLIT_PART(table_name, '.', 1), 'unknown') AS database_name,
        COALESCE(SPLIT_PART(table_name, '.', 2), 'unknown') AS schema_name,
        COALESCE(SPLIT_PART(table_name, '.', 3), table_name) AS table_name
    FROM SYS_QUERY_DETAIL
    WHERE LOWER(step_name) IN ('insert', 'merge', 'delete')
        AND table_name <> ''
)
SELECT DISTINCT
    q.user_id,
    q.query_id,
    RTRIM(u.usename) AS user_name,
    fq.query_text,
    qd.database_name,
    qd.schema_name,
    q.start_time AS start_time,
    q.end_time AS end_time,
    datediff(millisecond, q.start_time, q.end_time) AS duration,
    q.status,
    q.query_type
FROM queries AS q
    -- instances where query_detail has no entries of step 'insert', 'merge' or 'delete'
    -- means no table was affected so perform inner join to filter those out
    INNER JOIN query_detail AS qd
        ON q.query_id = qd.query_id
    INNER JOIN full_queries AS fq
        ON q.query_id = fq.query_id
    INNER JOIN pg_catalog.pg_user AS u
        ON q.user_id = u.usesysid
ORDER BY q.start_time DESC
"""
)


REDSHIFT_GET_ALL_RELATION_INFO = textwrap.dedent(
    """
    SELECT
      c.relname as name,
      -- Redshift stores a materialized view as relkind 'v', like a plain view. Only its
      -- definition tells them apart, and reading it needs no more than seeing the view.
      CASE
        WHEN c.relkind = 'v'
          AND LOWER(LTRIM(pg_catalog.pg_get_viewdef(c.oid))) LIKE 'create materialized view%'
        THEN 'm'
        ELSE c.relkind
      END AS relkind
    FROM pg_catalog.pg_class c
    LEFT JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
    WHERE (c.relkind IN ('r', 'S', 'f') {view_filter})
      AND n.nspname = :schema
    UNION
    SELECT
        tablename as name,
        'e' as relkind
    FROM svv_external_tables
    WHERE schemaname = :schema;
    """
)


REDSHIFT_GET_SCHEMA_COLUMN_INFO = textwrap.dedent(
    """
            SELECT
              n.nspname as "schema",
              c.relname as "table_name",
              att.attname as "name",
              format_encoding(att.attencodingtype::integer) as "encode",
              format_type(att.atttypid, att.atttypmod) as "type",
              att.attisdistkey as "distkey",
              att.attsortkeyord as "sortkey",
              att.attnotnull as "notnull",
              pg_catalog.col_description(att.attrelid, att.attnum)
                as "comment",
              adsrc,
              attnum,
              pg_catalog.format_type(att.atttypid, att.atttypmod),
              pg_catalog.pg_get_expr(ad.adbin, ad.adrelid) AS DEFAULT,
              n.oid as "schema_oid",
              c.oid as "table_oid"
            FROM pg_catalog.pg_class c
            LEFT JOIN pg_catalog.pg_namespace n
              ON n.oid = c.relnamespace
            JOIN pg_catalog.pg_attribute att
              ON att.attrelid = c.oid
            LEFT JOIN pg_catalog.pg_attrdef ad
              ON (att.attrelid, att.attnum) = (ad.adrelid, ad.adnum)
            WHERE n.nspname !~ '^pg_'
              AND att.attnum > 0
              AND NOT att.attisdropped
              AND n.nspname = :schema
            UNION
            SELECT
              view_schema as "schema",
              view_name as "table_name",
              col_name as "name",
              null as "encode",
              col_type as "type",
              null as "distkey",
              0 as "sortkey",
              null as "notnull",
              null as "comment",
              null as "adsrc",
              col_num as "attnum",
              col_type as "format_type",
              null as "default",
              null as "schema_oid",
              null as "table_oid"
            FROM pg_get_late_binding_view_cols() cols(
              view_schema name,
              view_name name,
              col_name name,
              col_type varchar,
              col_num int)
            WHERE view_schema = :schema
            UNION
            SELECT schemaname AS "schema",
               tablename AS "table_name",
               columnname AS "name",
               null AS "encode",
               -- Spectrum represents data types differently.
               -- Standardize, so we can infer types.
               CASE
                 WHEN external_type = 'int' THEN 'integer'
                 ELSE
                   replace(
                    replace(external_type, 'decimal', 'numeric'),
                    'varchar', 'character varying')
                 END
                    AS "type",
               null AS "distkey",
               0 AS "sortkey",
               null AS "notnull",
               null AS "comment",
               null AS "adsrc",
               columnnum AS "attnum",
               CASE
                 WHEN external_type = 'int' THEN 'integer'
                 ELSE
                   replace(
                    replace(external_type, 'decimal', 'numeric'),
                    'varchar', 'character varying')
                 END
                    AS "format_type",
               null AS "default",
               null AS "schema_oid",
               null AS "table_oid"
            FROM svv_external_columns
            WHERE schemaname = :schema
            ORDER BY "schema", "table_name", "attnum";
            """
)

REDSHIFT_EXTERNAL_TABLE_LOCATION = """
  SELECT schemaname, tablename, location
    FROM svv_external_tables
    where redshift_database_name = :database_name
"""


REDSHIFT_TABLE_COMMENTS = """
    SELECT n.nspname as schema,
            c.relname as table_name,
            pgd.description as table_comment
    FROM pg_catalog.pg_class c
        LEFT JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
        LEFT JOIN pg_catalog.pg_description pgd ON pgd.objsubid = 0 AND pgd.objoid = c.oid
    WHERE c.relkind in ('r', 'v', 'm', 'f', 'p')
      AND pgd.description IS NOT NULL
      AND n.nspname <> 'pg_catalog'
    ORDER BY "schema", "table_name";
"""

REDSHIFT_GET_DATABASE_NAMES = """
SELECT datname FROM pg_database
"""

# Used as a prefix by the query below, so it must stay clause-free: a WHERE or an
# ORDER BY added here has to be added to both.
REDSHIFT_GET_ALL_SCHEMAS = """
SELECT database_name, schema_name FROM SVV_ALL_SCHEMAS
"""

# The same view narrowed to one database, derived from the query above so the two
# cannot drift apart.
REDSHIFT_GET_SCHEMAS_FOR_DATABASE = REDSHIFT_GET_ALL_SCHEMAS + "WHERE database_name = :database\n"

# Databases the cluster does not hold locally show up in `pg_database`, but the
# server refuses a connection to them, so their metadata has to be read through
# the cross-database SVV_ALL_* catalog views below.
#
# SHOW DATABASES is the only one of the two that reports a catalog database
# mounted from Glue (`auto mounted catalog`, or one created from a Data Catalog
# ARN) - SVV_REDSHIFT_DATABASES covers only datashares from remote clusters and
# omits those entirely, so it is the fallback for clusters that predate SHOW.
REDSHIFT_SHOW_DATABASES = "SHOW DATABASES"

REDSHIFT_GET_DATABASE_TYPES = """
SELECT database_name, database_type FROM SVV_REDSHIFT_DATABASES
"""

REDSHIFT_GET_DATASHARE_TABLES = """
SELECT table_name, table_type, remarks
FROM SVV_ALL_TABLES
WHERE database_name = :database AND schema_name = :schema
"""

# The cross-database counterpart of REDSHIFT_GET_SCHEMA_COLUMN_INFO: same row shape,
# one query per schema, so both feed the dialect's column construction unchanged.
#
# SVV_ALL_COLUMNS splits the type across data_type/length/precision, while the
# connected path gets it pre-rendered from format_type(). Rebuilding it here rather
# than in Python is what lets the two share everything downstream. The CASE was
# checked against a live cluster: 529,885 local columns, zero disagreements with
# format_type(). Its two guards are both load-bearing --
#   * only real character/binary types take a length. Hive `string` reports
#     character_maximum_length 16383 and would otherwise render `string(16383)`.
#   * character varying reports -1 for some columns, hence the > 0.
# Every numeric type reports a precision (integer comes back 32,0), so only the
# scaled ones may render it.
REDSHIFT_GET_DATASHARE_SCHEMA_COLUMN_INFO = """
SELECT
    schema_name AS "schema",
    table_name,
    column_name AS name,
    CASE
      WHEN lower(data_type) IN ('character varying', 'character', 'binary varying')
           AND character_maximum_length IS NOT NULL AND character_maximum_length > 0
        THEN data_type || '(' || character_maximum_length || ')'
      WHEN lower(data_type) IN ('numeric', 'decimal') AND numeric_precision IS NOT NULL
        THEN data_type || '(' || numeric_precision || ',' || COALESCE(numeric_scale, 0) || ')'
      ELSE data_type
    END AS format_type,
    column_default AS "default",
    CASE WHEN upper(is_nullable) = 'NO' THEN TRUE ELSE FALSE END AS notnull,
    NULL AS encode,
    remarks AS comment,
    NULL AS distkey,
    0 AS sortkey,
    ordinal_position AS attnum
FROM SVV_ALL_COLUMNS
WHERE database_name = :database AND schema_name = :schema
ORDER BY table_name, ordinal_position
"""

REDSHIFT_TEST_GET_QUERIES = """
SELECT
    has_table_privilege('SVV_TABLE_INFO', 'SELECT') as can_access_svv_table_info,
    has_table_privilege('STL_QUERY', 'SELECT') as can_access_stl_query,
    has_table_privilege('STL_QUERYTEXT', 'SELECT') as can_access_stl_querytext,
    has_table_privilege('STL_SCAN', 'SELECT') as can_access_stl_scan,
    has_table_privilege('SVL_STORED_PROC_CALL', 'SELECT') as can_access_stl_stored_proc_call,
    has_table_privilege('STL_INSERT', 'SELECT') as can_access_stl_insert,
    has_table_privilege('STL_DELETE', 'SELECT') as can_access_stl_delete;
"""

REDSHIFT_SERVERLESS_TEST_GET_QUERIES = """
SELECT
    has_table_privilege('SYS_QUERY_HISTORY', 'SELECT') as can_access_sys_query_history,
    has_table_privilege('SYS_QUERY_TEXT', 'SELECT') as can_access_sys_query_text,
    has_table_privilege('SYS_QUERY_DETAIL', 'SELECT') as can_access_sys_query_detail,
    has_table_privilege('SYS_PROCEDURE_CALL', 'SELECT') as can_access_sys_procedure_call;
"""


REDSHIFT_GET_ALL_CONSTRAINTS = """
select
  n.nspname as "schema",
  c.relname as "table_name",
  t.contype as "constraint_type",
  t.conkey,
  pg_catalog.pg_get_constraintdef(t.oid, true)::varchar(512) as condef,
  a.attname as "column_name"
FROM pg_catalog.pg_class c
LEFT JOIN pg_catalog.pg_namespace n
  ON n.oid = c.relnamespace
JOIN pg_catalog.pg_constraint t
  ON t.conrelid = c.oid
JOIN pg_catalog.pg_attribute a
  ON t.conrelid = a.attrelid AND a.attnum = ANY(t.conkey)
WHERE n.nspname not like '^pg_' and schema=:schema
UNION
SELECT
  s.schemaname AS "schema",
  c.tablename AS "table_name",
  'p' as "constraint_type",
  null as conkey,
  null as condef,
  c.columnname as "column_name"
FROM
    svv_external_columns c
    JOIN svv_external_schemas s ON s.schemaname = c.schemaname
where 1 and schema=:schema;
"""

# Redshift views definitions only contains the select query
# hence we are appending "create view <schema>.<table> as " to select query
# to generate the column level lineage
REDSHIFT_GET_ALL_RELATIONS = """
    (SELECT
        c.relkind,
        n.oid as "schema_oid",
        n.nspname as "schema",
        c.oid as "rel_oid",
        c.relname,
        CASE c.reldiststyle
        WHEN 0 THEN 'EVEN' WHEN 1 THEN 'KEY' WHEN 8 THEN 'ALL' END
        AS "diststyle",
        c.relowner AS "owner_id",
        u.usename AS "owner_name",
        CAST(pg_catalog.pg_get_viewdef(c.oid, true) AS TEXT)
        AS "view_definition",
        pg_catalog.array_to_string(c.relacl, '\n') AS "privileges"
    FROM pg_catalog.pg_class c
            LEFT JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_catalog.pg_user u ON u.usesysid = c.relowner
    WHERE c.relkind IN ('r', 'v', 'm', 'S', 'f')
        AND n.nspname !~ '^pg_' {schema_clause} {table_clause}
        {limit_clause})
    UNION
    (SELECT
        'r' AS "relkind",
        s.esoid AS "schema_oid",
        s.schemaname AS "schema",
        null AS "rel_oid",
        t.tablename AS "relname",
        null AS "diststyle",
        s.esowner AS "owner_id",
        u.usename AS "owner_name",
        null AS "view_definition",
        null AS "privileges"
    FROM
        svv_external_tables t
        JOIN svv_external_schemas s ON s.schemaname = t.schemaname
        JOIN pg_catalog.pg_user u ON u.usesysid = s.esowner
    where 1 {schema_clause} {table_clause}
    ORDER BY "relkind", "schema_oid", "schema"
    {limit_clause});
    """


REDSHIFT_GET_STORED_PROCEDURES = textwrap.dedent(
    """
SELECT
    p.proname as name,
    b.usename as owner,
    p.prosrc as definition
FROM
    pg_catalog.pg_namespace n
JOIN pg_catalog.pg_proc_info p ON
    pronamespace = n.oid
join pg_catalog.pg_user b on
    b.usesysid = p.proowner
where nspname = '{schema_name}'
    and p.proowner <> 1;
    """
)


REDSHIFT_GET_STORED_PROCEDURE_QUERIES = textwrap.dedent(
    """
with SP_HISTORY as (
    select
        querytxt as procedure_text,
        starttime as procedure_start_time,
        endtime as procedure_end_time,
        pid as procedure_session_id
    from SVL_STORED_PROC_CALL
    where aborted = 0
      and starttime >= '{start_date}'
),
Q_HISTORY as (
    select
        querytxt as query_text,
        case
            when querytxt ilike '%%MERGE%%' then 'MERGE'
            when querytxt ilike '%%UPDATE%%' then 'UPDATE'
            when querytxt ilike '%%CREATE%%AS%%' then 'CREATE_TABLE_AS_SELECT'
            when querytxt ilike '%%INSERT%%' then 'INSERT'
        else 'UNKNOWN' end query_type,
        database as query_database_name,
        pid as query_session_id,
        starttime as query_start_time,
        endtime as query_end_time,
        cast(b.usename as varchar) as query_user_name
    from STL_QUERY q
    join pg_catalog.pg_user b
      on b.usesysid = q.userid
    where label not in ('maintenance', 'metrics', 'health')
      and querytxt not like '/* {{"app": "OpenMetadata", %%}} */%%'
      and querytxt not like '/* {{"app": "dbt", %%}} */%%'
      and starttime >= '{start_date}'
      and userid <> 1
)
select
    trim(sp.procedure_text) procedure_text,
    sp.procedure_start_time,
    sp.procedure_end_time,
    trim(q.query_text) query_text,
    q.query_type,
    trim(q.query_database_name) query_database_name,
    null as query_schema_name,
    q.query_start_time,
    q.query_end_time,
    trim(q.query_user_name) query_user_name
from SP_HISTORY sp
  join Q_HISTORY q
    on sp.procedure_session_id = q.query_session_id
   and q.query_start_time between sp.procedure_start_time and sp.procedure_end_time
   and q.query_end_time between sp.procedure_start_time and sp.procedure_end_time
order by procedure_start_time DESC
    """
)

REDSHIFT_SERVERLESS_GET_STORED_PROCEDURE_QUERIES = textwrap.dedent(
    """
WITH SP_HISTORY AS (
    SELECT
        spcall.query_text AS procedure_text,
        spcall.start_time AS procedure_start_time,
        spcall.end_time AS procedure_end_time,
        spcall.query_id AS procedure_query_id,
        qh.session_id AS procedure_session_id
    FROM SYS_PROCEDURE_CALL spcall
        LEFT JOIN SYS_QUERY_HISTORY qh
          ON spcall.query_id = qh.query_id
    WHERE LOWER(spcall.status) = 'success'
      AND spcall.start_time >= '{start_date}'
),
Q_HISTORY AS (
    SELECT
        query_text,
        CASE
            WHEN query_text ILIKE '%%MERGE%%' THEN 'MERGE'
            WHEN query_text ILIKE '%%UPDATE%%' THEN 'UPDATE'
            WHEN query_text ILIKE '%%CREATE%%AS%%' THEN 'CREATE_TABLE_AS_SELECT'
            WHEN query_text ILIKE '%%INSERT%%' THEN 'INSERT'
        ELSE 'UNKNOWN' END query_type,
        database_name AS query_database_name,
        session_id as query_session_id,
        start_time AS query_start_time,
        end_time AS query_end_time,
        CAST(b.usename AS varchar) AS query_user_name
    FROM SYS_QUERY_HISTORY q
        JOIN pg_catalog.pg_user b
        ON b.usesysid = q.user_id
    WHERE LOWER(q.query_label) NOT IN ('maintenance', 'metrics', 'health')
      AND q.query_text NOT LIKE '/* {{"app": "OpenMetadata", %%}} */%%'
      AND q.query_text NOT LIKE '/* {{"app": "dbt", %%}} */%%'
      AND LOWER(q.status) = 'success'
      AND q.start_time >= '{start_date}'
      AND q.user_id <> 1
)
SELECT
    TRIM(sp.procedure_text) procedure_text,
    sp.procedure_start_time,
    sp.procedure_end_time,
    TRIM(q.query_text) query_text,
    q.query_type,
    TRIM(q.query_database_name) query_database_name,
    null AS query_schema_name,
    q.query_start_time,
    q.query_end_time,
    TRIM(q.query_user_name) query_user_name
FROM SP_HISTORY sp
  JOIN Q_HISTORY q
    ON sp.procedure_session_id = q.query_session_id
   AND q.query_start_time BETWEEN sp.procedure_start_time AND sp.procedure_end_time
   AND q.query_end_time BETWEEN sp.procedure_start_time AND sp.procedure_end_time
ORDER BY procedure_start_time DESC
    """
)


REDSHIFT_LIFE_CYCLE_QUERY = textwrap.dedent(
    """
select "table" as table_name,
create_time as created_at
from pg_catalog.svv_table_info o
where o.schema = '{schema_name}'
and o.database = '{database_name}'
"""
)

REDSHIFT_TABLE_CHANGES_QUERY = """
SELECT
    query_text
FROM SYS_QUERY_HISTORY
WHERE status = 'success'
  AND (
    query_type = 'DDL' OR
    (query_type = 'UTILITY' AND query_text ilike '%%COMMENT ON%%') OR
    (query_type = 'CTAS' AND query_text ilike '%%CREATE TABLE%%')
  )
  and database_name = :database
  and end_time >= :start_date
ORDER BY end_time DESC
"""


# stl_insert and stl_delete hold one row per slice. Joining them row by row multiplies an
# UPDATE's count by the number of slices it deleted from, so each side is summed per
# query and table first.
REDSHIFT_SYSTEM_METRICS_QUERY = """
with inserted as (
    select query, tbl, SUM("rows") AS "rows", MIN(starttime) AS starttime
    from pg_catalog.stl_insert
    where DATE(starttime) >= CURRENT_DATE - 1
    group by query, tbl
),
deleted as (
    select query, tbl, SUM("rows") AS "rows", MIN(starttime) AS starttime
    from pg_catalog.stl_delete
    where DATE(starttime) >= CURRENT_DATE - 1
    group by query, tbl
),
data as (
    select
        {alias}.*
    from
        inserted si
        {join_type} join deleted sd on si.query = sd.query and si.tbl = sd.tbl
    where
        {condition}
)
SELECT
    SUM(data."rows") AS "rows",
    sti."database",
    sti."schema",
    sti."table",
    DATE_TRUNC('second', data.starttime) AS starttime
FROM
    data
    INNER JOIN  pg_catalog.svv_table_info sti ON data.tbl = sti.table_id
where
    sti."database" = '{database}' AND
    sti."schema" = '{schema}' AND
    "rows" != 0 AND
    DATE(data.starttime) >= CURRENT_DATE - 1
GROUP BY 2,3,4,5
ORDER BY 5 DESC
"""

# output_rows from SYS_QUERY_DETAIL should match rows from stl_insert/stl_delete
# It’s often wrong (usually too high). I noticed that sometimes the 'scan' step  # noqa: RUF003
# with plan_parent_id > 0 and plan_node_id > 0 gives the correct count, taking the
# min id if there are multiple scans. It worked in all the cases I tried, but it’s  # noqa: RUF003
# not really reliable for general use.
# For now, we just use the number of queries as a placeholder until we figure out
# a proper fix.
REDSHIFT_SERVERLESS_SYSTEM_METRICS_QUERY = """
WITH data AS (
    SELECT
        {alias}.output_rows AS rows,
        COALESCE(SPLIT_PART({alias}.table_name, '.', 1), 'unknown') AS database,
        COALESCE(SPLIT_PART({alias}.table_name, '.', 2), 'unknown') AS schema,
        COALESCE(SPLIT_PART({alias}.table_name, '.', 3), {alias}.table_name) AS table,
        DATE_TRUNC('second', {alias}.start_time) AS starttime
    FROM (
            SELECT *
            FROM SYS_QUERY_DETAIL
            WHERE lower(step_name) = 'insert'
        ) si
        {join_type} JOIN (
            SELECT *
            FROM SYS_QUERY_DETAIL
            WHERE lower(step_name) = 'delete'
        ) sd
        ON si.query_id = sd.query_id
    WHERE
        {condition}
        AND {alias}.table_name <> ''
        AND DATE({alias}.start_time) >= CURRENT_DATE - 1
        AND {alias}.output_rows <> 0
)
SELECT
    COUNT(data.rows) as rows,
    data.database,
    data.schema,
    data.table,
    data.starttime
FROM data
WHERE
    lower(data.database) = lower('{database}')
    AND lower(data.schema) = lower('{schema}')
GROUP BY
    data.database,
    data.schema,
    data.table,
    data.starttime
ORDER BY data.starttime DESC;
"""

# Ideally, all serverless specific queries defined here should work with
# both Redshift Serverless and Provisioned since sys views are available
# in both instances. However, it still needs to be tested in Provisioned
# clusters.
# Ref: https://github.com/open-metadata/OpenMetadata/pull/6568/files#diff-65e5e8591345679be6a347ea29c4d283d5ca9aa723ef788c9a2524344de49ff3R17

REDSHIFT_TEST_GET_QUERIES_MAP = {
    RedshiftInstanceType.PROVISIONED: REDSHIFT_TEST_GET_QUERIES,
    RedshiftInstanceType.SERVERLESS: REDSHIFT_SERVERLESS_TEST_GET_QUERIES,
}

REDSHIFT_SQL_STATEMENT_MAP = {
    RedshiftInstanceType.PROVISIONED: REDSHIFT_SQL_STATEMENT,
    RedshiftInstanceType.SERVERLESS: REDSHIFT_SERVERLESS_SQL_STATEMENT,
}

REDSHIFT_GET_STORED_PROCEDURE_QUERIES_MAP = {
    RedshiftInstanceType.PROVISIONED: REDSHIFT_GET_STORED_PROCEDURE_QUERIES,
    RedshiftInstanceType.SERVERLESS: REDSHIFT_SERVERLESS_GET_STORED_PROCEDURE_QUERIES,
}

REDSHIFT_SYSTEM_METRICS_QUERY_MAP = {
    RedshiftInstanceType.PROVISIONED: REDSHIFT_SYSTEM_METRICS_QUERY,
    RedshiftInstanceType.SERVERLESS: REDSHIFT_SERVERLESS_SYSTEM_METRICS_QUERY,
}
