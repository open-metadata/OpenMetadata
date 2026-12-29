import textwrap

EXASOL_SQL_STATEMENT = textwrap.dedent(
    """
    SELECT
      s.sql_text "query_text",
      s.command_name "query_type",
      se.user_name "user_name",
      s.start_time "start_time",
      s.stop_time "end_time",
      s.duration "duration"
    FROM EXA_STATISTICS.EXA_DBA_AUDIT_SQL s
    JOIN EXA_STATISTICS.EXA_DBA_AUDIT_SESSIONS se
    ON s.SESSION_ID = se.SESSION_ID
    WHERE s.sql_text NOT LIKE '/* {{"app": "OpenMetadata", %%}} */%%'
    AND s.success = TRUE
    AND s.sql_text NOT LIKE '/* {{"app": "dbt", %%}} */%%'
    AND s.start_time between
      CONVERT_TZ(TO_TIMESTAMP('{start_time}'), 'UTC', DBTIMEZONE)
      AND CONVERT_TZ(TO_TIMESTAMP('{end_time}'), 'UTC', DBTIMEZONE)
    {filters}
    LIMIT {result_limit}
    """
)

EXASOL_TEST_GET_QUERIES = textwrap.dedent(
    """
    SELECT
      s.sql_text,
      s.command_name,
      se.user_name,
      s.start_time,
      s.stop_time,
      s.duration
    FROM EXA_STATISTICS.EXA_DBA_AUDIT_SQL s
    JOIN EXA_STATISTICS.EXA_DBA_AUDIT_SESSIONS se
    ON s.SESSION_ID = se.SESSION_ID
    LIMIT 1
    """
)

EXASOL_SYSTEM_METRICS_QUERY = textwrap.dedent(
    """
    SELECT
      :database_name AS "database",
      :schema AS "schema",
      :table AS "table",
      s.start_time AS "starttime",
      s.row_count AS "rows"
    FROM EXA_STATISTICS.EXA_DBA_AUDIT_SQL s
    WHERE s.command_name = :operation
      AND s.success = TRUE
      AND s.start_time >= CONVERT_TZ(CAST(:window_start AS TIMESTAMP), 'UTC', DBTIMEZONE)
      AND s.start_time < CONVERT_TZ(CAST(:window_end AS TIMESTAMP), 'UTC', DBTIMEZONE)
      AND UPPER(s.sql_text) REGEXP_LIKE :table_match_pattern
      AND s.sql_text NOT LIKE '/* {"app": "OpenMetadata", %} */%'
      AND s.sql_text NOT LIKE '/* {"app": "dbt", %} */%'
"""
)
