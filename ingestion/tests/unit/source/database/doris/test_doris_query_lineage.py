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
Doris query lineage: the `INSERT ... SELECT` and `CREATE TABLE ... AS SELECT` statements of
`__internal_schema.audit_log`
"""

import time
from copy import deepcopy
from datetime import datetime
from unittest.mock import MagicMock, patch

import pytest
import sqlglot
from sqlglot import exp

from metadata.ingestion.lineage.models import ConnectionTypeDialectMapper, Dialect
from metadata.ingestion.lineage.parser import LineageParser
from metadata.ingestion.source.database.doris.lineage import DorisLineageSource, parseable_statement
from metadata.ingestion.source.database.doris.queries import DORIS_TEST_GET_QUERIES

LINEAGE_SOURCE = {
    "type": "doris-lineage",
    "serviceName": "local_doris",
    "serviceConnection": {"config": {"type": "Doris", "username": "om", "hostPort": "doris:9030"}},
    "sourceConfig": {"config": {"type": "DatabaseLineage", "resultLimit": 500}},
}

DORIS_DIALECT = ConnectionTypeDialectMapper.dialect_of("Doris")


def lineage_source(**source_config) -> DorisLineageSource:
    config = deepcopy(LINEAGE_SOURCE)
    config["sourceConfig"]["config"].update(source_config)
    with patch("metadata.ingestion.source.database.query_parser_source.QueryParserSource.test_connection"):
        return DorisLineageSource.create(config, MagicMock())


def connected(source: DorisLineageSource, *results) -> MagicMock:
    """Give the source an engine whose connection answers its statements with `results`, in order"""
    conn = MagicMock()
    conn.execute.side_effect = results
    source.engine = MagicMock()
    source.engine.connect.return_value.__enter__.return_value = conn
    return conn


def lineage_statement(**source_config) -> str:
    return lineage_source(**source_config).get_sql_statement(
        start_time=datetime(2026, 11, 19), end_time=datetime(2026, 11, 20)
    )


def test_doris_connections_run_query_lineage(caplog):
    """The workflow parses the query log only for a connection that declares supportsLineageExtraction"""
    source = lineage_source(processViewLineage=False)

    with patch.object(DorisLineageSource, "yield_query_lineage", return_value=iter(["query lineage"])):
        assert list(source._iter()) == ["query lineage"]
    assert "Lineage extraction is not supported" not in caplog.text


@pytest.mark.parametrize(
    ("filter_condition", "end_of_filters"),
    [
        (None, "  )\nORDER BY `time` DESC"),
        ("`user` <> 'etl'", "  ) AND (`user` <> 'etl')\nORDER BY `time` DESC"),
    ],
    ids=["filters", "filters_and_filter_condition"],
)
def test_lineage_reads_insert_select_and_ctas(filter_condition, end_of_filters):
    sql = lineage_statement(filterCondition=filter_condition)

    sqlglot.parse_one(sql, read="doris")
    assert "AND stmt_type IN ('INSERT', 'CREATE')" in sql
    # Statistics collection; a session marked internal by SHOW TABLE STATUS still counts
    assert "AND NOT (is_internal = 1 AND db = '__internal_schema')" in sql
    assert "is_internal = 0" not in sql
    # A CTAS can leave out AS
    for statement in ("insert%%into%%select", "insert%%overwrite%%select", "create%%table%%select"):
        assert f"LOWER(stmt) LIKE '%%{statement}%%'" in sql
    # Materialized views get their lineage from their definition; their DDL is dropped after the read (see below)
    assert "materialized" not in sql.lower()
    assert end_of_filters in sql


def test_probe_reads_every_column_of_the_lineage_statement():
    def columns(sql: str) -> set[str]:
        return {column.name for column in sqlglot.parse_one(sql, read="doris").find_all(exp.Column)}

    # prepare() and the GetQueries step catch a query log the statement cannot read
    assert columns(lineage_statement()) <= columns(DORIS_TEST_GET_QUERIES)


@pytest.mark.parametrize(("process_query_lineage", "probed"), [(True, True), (False, False)])
def test_view_lineage_alone_does_not_probe_the_query_log(process_query_lineage, probed):
    """prepare() leaves the query log alone; the connection test, patched out here, runs its own step"""
    source = lineage_source(processQueryLineage=process_query_lineage)
    audit_enabled = MagicMock()
    audit_enabled.scalar.return_value = 1
    conn = connected(source, MagicMock(), audit_enabled)

    source.prepare()

    assert conn.execute.called is probed


@pytest.mark.parametrize(
    ("statement", "parsed"),
    [
        ("INSERT INTO t WITH LABEL l1 SELECT a FROM s", "INSERT INTO t SELECT a FROM s"),
        ("insert into db.t with label `load-2` (a) select a from s", "insert into db.t (a) select a from s"),
        (
            "INSERT OVERWRITE TABLE t PARTITION(p1) WITH LABEL l3 SELECT a FROM s",
            "INSERT OVERWRITE TABLE t PARTITION(p1) SELECT a FROM s",
        ),
        # A CTE named label, and a label in the query, are left alone
        (
            "INSERT INTO t WITH label AS (SELECT a FROM s) SELECT a FROM label",
            "INSERT INTO t WITH label AS (SELECT a FROM s) SELECT a FROM label",
        ),
        ("INSERT INTO t SELECT 'with label l4' FROM s", "INSERT INTO t SELECT 'with label l4' FROM s"),
        ("INSERT INTO t SELECT a FROM s", "INSERT INTO t SELECT a FROM s"),
        # The hints in brackets, after the table, the label or the column list
        ("INSERT INTO t [noshuffle] SELECT a FROM s", "INSERT INTO t SELECT a FROM s"),
        ("INSERT INTO t WITH LABEL l5 (a) [shuffle] SELECT a FROM s", "INSERT INTO t (a) SELECT a FROM s"),
        ("insert into t (a, b)[ shuffle , streaming ] select a, b from s", "insert into t (a, b) select a, b from s"),
        # A bracket inside a quoted name, and an array in the query, are left alone
        ("INSERT INTO `t[1]` SELECT a FROM s", "INSERT INTO `t[1]` SELECT a FROM s"),
        ("INSERT INTO t SELECT [1, 2] FROM s", "INSERT INTO t SELECT [1, 2] FROM s"),
        # A comment before the statement is stepped over, even one that holds "select"
        (
            "/* select new orders */ INSERT INTO t WITH LABEL l7 SELECT a FROM s",
            "/* select new orders */ INSERT INTO t SELECT a FROM s",
        ),
        # Partitions are written as PARTITION (...), the one way the parser reads; TEMPORARY stays as a comment
        (
            "INSERT INTO t TEMPORARY PARTITION (tp1) SELECT a FROM s",
            "INSERT INTO t /* TEMPORARY */ PARTITION (tp1) SELECT a FROM s",
        ),
        (
            "INSERT INTO t temporary partitions (tp1, tp2) WITH LABEL l8 SELECT a FROM s",
            "INSERT INTO t /* TEMPORARY */ PARTITION (tp1, tp2) SELECT a FROM s",
        ),
        ("INSERT INTO t PARTITIONS (p1, p2) SELECT a FROM s", "INSERT INTO t PARTITION (p1, p2) SELECT a FROM s"),
        (
            "INSERT INTO t PARTITION p1 (a) [shuffle] SELECT a FROM s",
            "INSERT INTO t PARTITION (p1) (a) SELECT a FROM s",
        ),
        (
            "INSERT INTO t TEMPORARY PARTITION `tp-1` SELECT a FROM s",
            "INSERT INTO t /* TEMPORARY */ PARTITION (`tp-1`) SELECT a FROM s",
        ),
        (
            "INSERT OVERWRITE TABLE t PARTITIONS (*) SELECT a FROM s",
            "INSERT OVERWRITE TABLE t PARTITION (*) SELECT a FROM s",
        ),
        # Those the parser reads are left as written: auto-detected and static partitions
        (
            "INSERT OVERWRITE TABLE t PARTITION(*) SELECT a FROM s",
            "INSERT OVERWRITE TABLE t PARTITION(*) SELECT a FROM s",
        ),
        (
            "INSERT INTO t PARTITION (dt = '2026-11-29') SELECT a FROM s",
            "INSERT INTO t PARTITION (dt = '2026-11-29') SELECT a FROM s",
        ),
        # A table and a column named partitions
        ("INSERT INTO partitions (partitions) SELECT a FROM s", "INSERT INTO partitions (partitions) SELECT a FROM s"),
        # The branch of the table stays as a comment
        ("INSERT INTO db.t@branch(b1) SELECT a FROM s", "INSERT INTO db.t /* @branch(b1) */ SELECT a FROM s"),
        # A CTE that leads the INSERT moves in front of its query, wherever it holds parentheses, an "insert" or
        # brackets
        (
            "WITH c AS (SELECT a FROM s) INSERT INTO t [shuffle] SELECT a FROM c",
            "INSERT INTO t WITH c AS (SELECT a FROM s) SELECT a FROM c",
        ),
        (
            "with c as (select ')insert into x [y]' as a, max(b) from s) insert into t with label l9 select a from c",
            "insert into t with c as (select ')insert into x [y]' as a, max(b) from s) select a from c",
        ),
        (
            "/* nightly */ WITH c AS (SELECT a FROM s) INSERT INTO t PARTITIONS (p1) (a) SELECT a FROM c",
            "/* nightly */ INSERT INTO t PARTITION (p1) (a) WITH c AS (SELECT a FROM s) SELECT a FROM c",
        ),
        # Doris nests block comments, in the CTE too
        (
            "WITH c AS (SELECT a FROM s /* was: WHERE x IN (SELECT y FROM z /* old */) */) "
            "INSERT INTO t WITH LABEL l10 [shuffle] SELECT a FROM c",
            "INSERT INTO t WITH c AS (SELECT a FROM s /* was: WHERE x IN (SELECT y FROM z /* old */) */) SELECT a FROM c",
        ),
        # A query in parentheses after the table is no column list: the CTE goes in front of it
        (
            "WITH c AS (SELECT a FROM s) INSERT INTO t (SELECT a FROM c)",
            "INSERT INTO t WITH c AS (SELECT a FROM s) (SELECT a FROM c)",
        ),
        (
            "WITH c AS (SELECT a FROM s) INSERT INTO t WITH LABEL l11 (SELECT a FROM c)",
            "INSERT INTO t WITH c AS (SELECT a FROM s) (SELECT a FROM c)",
        ),
        # A line comment after the CTE keeps the newline that ends it
        (
            "WITH c AS (SELECT a FROM s)\n-- nightly\nINSERT INTO t [shuffle] SELECT a FROM c",
            "INSERT INTO t WITH c AS (SELECT a FROM s)\n-- nightly\n SELECT a FROM c",
        ),
        # A CTE that leads no INSERT is left as written
        (
            "WITH c AS (SELECT 'insert into x [y]' AS a FROM s) SELECT a FROM c",
            "WITH c AS (SELECT 'insert into x [y]' AS a FROM s) SELECT a FROM c",
        ),
        # A CTAS is left as written, its comment too
        (
            "CREATE TABLE t2 COMMENT 'nightly [etl] copy, with label x' AS SELECT a FROM s",
            "CREATE TABLE t2 COMMENT 'nightly [etl] copy, with label x' AS SELECT a FROM s",
        ),
    ],
)
def test_clauses_the_parser_cannot_read_are_rewritten(statement, parsed):
    assert parseable_statement(statement) == parsed


def test_a_crafted_cte_does_not_stall_the_search_for_the_insert():
    """The search for the INSERT after a CTE reads each character once, a string that ends at a backslash at the end of
    the statement too"""
    crafted = "WITH c AS (SELECT 1 AS a /* x /* y */ " + "'\\" * 50000 + " */) INSERT INTO t SELECT a FROM c -- \\"

    start = time.perf_counter()
    parseable_statement(crafted)

    assert time.perf_counter() - start < 5


def query_log_row(query_text: str) -> MagicMock:
    row = MagicMock()
    row._asdict.return_value = {
        "start_time": datetime(2026, 11, 20, 8, 45, 33),
        "end_time": datetime(2026, 11, 20, 8, 45, 35),
        "duration": 2104,
        "database_name": "internal",
        "schema_name": "om_verify",
        "user_name": "etl",
        "aborted": False,
        "query_text": query_text,
    }
    return row


def test_query_log_rows_become_lineage_queries():
    source = lineage_source()
    connected(source, [query_log_row("INSERT INTO t_target WITH LABEL lbl_1 (region) SELECT region FROM t_uniq")])

    queries = list(source.query_lineage_producer())

    assert [query.query for query in queries] == ["INSERT INTO t_target (region) SELECT region FROM t_uniq"]
    # The catalog: lineage resolves `internal` to the service's database (test_doris_view_lineage.py)
    assert queries[0].databaseName == "internal"
    assert queries[0].databaseSchema == "om_verify"
    assert queries[0].dialect == Dialect.MYSQL.value


@pytest.mark.parametrize(
    ("statement", "read"),
    [
        pytest.param("CREATE TABLE t_ctas AS SELECT region FROM t_uniq", True, id="ctas"),
        pytest.param("CREATE TABLE t_copy SELECT region FROM t_uniq", True, id="ctas_without_as"),
        # Doris does not audit the runs of a scheduled insert job, so its definition is the trace of the flow
        pytest.param(
            "CREATE JOB j_daily ON SCHEDULE EVERY 1 DAY DO INSERT INTO t_target SELECT region, COUNT(*), SUM(score) "
            "FROM t_uniq GROUP BY region",
            True,
            id="insert_job",
        ),
        pytest.param(
            "CREATE TABLE t_views AS SELECT mv_name FROM materialized_view_log",
            True,
            id="ctas_reading_a_table_named_after_views",
        ),
        # Its name, a property or a comment with "table" in it makes the DDL match the CTAS pattern
        pytest.param(
            "CREATE MATERIALIZED VIEW mv_region_table BUILD IMMEDIATE REFRESH COMPLETE ON MANUAL "
            "DISTRIBUTED BY RANDOM BUCKETS 1 AS SELECT region, COUNT(*) AS c FROM t_uniq GROUP BY region",
            False,
            id="materialized_view",
        ),
        pytest.param(
            "/* nightly */\n-- rebuilt by etl\ncreate  materialized\nview IF NOT EXISTS mv_a "
            "PROPERTIES ('excluded_trigger_tables' = 't_dim') AS SELECT region FROM t_uniq",
            False,
            id="materialized_view_after_comments",
        ),
        pytest.param("CREATE OR REPLACE VIEW v_table AS SELECT region FROM t_uniq", False, id="view"),
        # Comments are stepped over one at a time: a run of them takes no longer than its length
        pytest.param(
            "/* etl */ " * 1000
            + "INSERT INTO t_target SELECT region, COUNT(*), SUM(score) FROM t_uniq GROUP BY region",
            True,
            id="insert_after_a_thousand_comments",
        ),
        pytest.param(
            "/* etl */ " * 1000 + "CREATE VIEW v_t AS SELECT region FROM t_uniq",
            False,
            id="view_after_a_thousand_comments",
        ),
        # Doris nests block comments
        pytest.param(
            "/* nightly /* v2 */ rebuild */ CREATE VIEW v_table AS SELECT region FROM t_uniq",
            False,
            id="view_after_a_nested_comment",
        ),
        # A name holding "select" makes a CREATE TABLE ... LIKE, which copies no rows, match the CTAS pattern
        pytest.param("CREATE TABLE IF NOT EXISTS sales.orders_selected LIKE sales.orders", False, id="table_like"),
    ],
)
def test_ddl_without_query_lineage_is_not_read(statement, read):
    """View lineage reads the current definitions of views and materialized views; CREATE TABLE ... LIKE copies no
    rows"""
    source = lineage_source()
    connected(source, [query_log_row(statement)])

    assert [query.query for query in source.query_lineage_producer()] == ([statement] if read else [])


def table_names(tables) -> set[str]:
    return {str(table) for table in tables}


@pytest.mark.parametrize(
    ("statement", "sources", "target"),
    [
        pytest.param(
            "INSERT INTO om_verify.t_target (region, total) SELECT region, SUM(score) FROM om_verify.t_uniq "
            "GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="insert_select",
        ),
        pytest.param(
            "INSERT OVERWRITE TABLE om_verify.t_target SELECT region, SUM(score) FROM om_verify.t_uniq GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="insert_overwrite",
        ),
        pytest.param(
            "INSERT OVERWRITE TABLE om_verify.t_types PARTITION(p202601) SELECT * FROM om_verify.t_types WHERE k_id > 0",
            {"om_verify.t_types"},
            "om_verify.t_types",
            id="insert_overwrite_partition",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_target WITH LABEL lbl_1 SELECT region, SUM(score) FROM om_verify.t_uniq "
            "GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="insert_with_label",
        ),
        pytest.param(
            "CREATE TABLE om_verify.t_ctas AGGREGATE KEY(region) DISTRIBUTED BY HASH(region) BUCKETS 1 "
            'PROPERTIES("replication_num"="1") AS SELECT region, SUM(score) AS s FROM om_verify.t_uniq GROUP BY region',
            {"om_verify.t_uniq"},
            "om_verify.t_ctas",
            id="create_table_as_select",
        ),
        pytest.param(
            "INSERT INTO internal.om_verify.t_target SELECT o.region, SUM(o.amount) FROM hive_prod.sales.orders o "
            "GROUP BY o.region",
            {"hive_prod.sales.orders"},
            "internal.om_verify.t_target",
            id="catalog_qualified_names",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_target (region, total) WITH s AS (SELECT region, score FROM om_verify.t_uniq) "
            "SELECT region, SUM(score) FROM s GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="cte",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_target (region, total) SELECT /*+ SET_VAR(query_timeout = 600) */ region, "
            "SUM(score) FROM om_verify.t_uniq GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="hint",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_target (region, total) SELECT region, SUM(score) FROM om_verify.t_uniq "
            "PARTITION(p1) GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="source_partition",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_target [noshuffle] SELECT region, COUNT(*), SUM(score) FROM om_verify.t_uniq "
            "GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="bracket_hint",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_target WITH LABEL lbl_3 (region, total) [shuffle] SELECT region, SUM(score) "
            "FROM om_verify.t_uniq GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="label_and_bracket_hint",
        ),
        pytest.param(
            "/* select new orders */ INSERT INTO om_verify.t_target WITH LABEL lbl_4 (region, total) "
            "SELECT region, SUM(score) FROM om_verify.t_uniq GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="comment_holding_select",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_types TEMPORARY PARTITION (tp202601) SELECT * FROM om_verify.t_types WHERE k_id > 0",
            {"om_verify.t_types"},
            "om_verify.t_types",
            id="temporary_partition",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_types PARTITIONS (p202601, p202602) SELECT * FROM om_verify.t_types WHERE k_id > 0",
            {"om_verify.t_types"},
            "om_verify.t_types",
            id="partitions",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_types PARTITION p202601 SELECT * FROM om_verify.t_types WHERE k_id > 0",
            {"om_verify.t_types"},
            "om_verify.t_types",
            id="partition_without_parentheses",
        ),
        pytest.param(
            "INSERT OVERWRITE TABLE om_verify.t_types PARTITIONS (*) SELECT * FROM om_verify.t_types WHERE k_id > 0",
            {"om_verify.t_types"},
            "om_verify.t_types",
            id="auto_detected_partitions",
        ),
        pytest.param(
            "INSERT INTO iceberg_prod.sales.orders@branch(audit) SELECT * FROM om_verify.t_orders",
            {"om_verify.t_orders"},
            "iceberg_prod.sales.orders",
            id="branch",
        ),
        pytest.param(
            "WITH s AS (SELECT region, score FROM om_verify.t_uniq) INSERT INTO om_verify.t_target [shuffle] "
            "SELECT region, SUM(score) FROM s GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="leading_cte_and_bracket_hint",
        ),
        pytest.param(
            "WITH orders AS (SELECT region, amount FROM staging.orders WHERE amount > 0) "
            "INSERT INTO sales.region_totals (SELECT region, amount AS total FROM orders)",
            {"staging.orders"},
            "sales.region_totals",
            id="leading_cte_and_parenthesized_query",
        ),
        pytest.param(
            "CREATE JOB j_daily ON SCHEDULE EVERY 1 DAY DO INSERT INTO om_verify.t_target SELECT region, COUNT(*), "
            "SUM(score) FROM om_verify.t_uniq GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="insert_job",
        ),
        pytest.param(
            "CREATE TABLE om_verify.t_copy DISTRIBUTED BY HASH(region) BUCKETS 1 SELECT region, score FROM om_verify.t_uniq",
            {"om_verify.t_uniq"},
            "om_verify.t_copy",
            id="create_table_select_without_as",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_target (region, total) SELECT region, SUM(score) FROM om_verify.t_uniq "
            "TABLET(10001) GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="source_tablet",
        ),
        pytest.param(
            "INSERT INTO om_verify.t_target (region, total) SELECT region, SUM(score) FROM om_verify.t_uniq "
            "TABLESAMPLE(10 PERCENT) GROUP BY region",
            {"om_verify.t_uniq"},
            "om_verify.t_target",
            id="tablesample",
        ),
        pytest.param(
            "INSERT INTO t_target SELECT region, COUNT(*), SUM(e) FROM t_uniq LATERAL VIEW explode([1,2,3]) tmp AS e "
            "GROUP BY region",
            {"<default>.t_uniq"},
            "<default>.t_target",
            id="lateral_view",
        ),
    ],
)
def test_doris_write_statements_parse_into_table_lineage(statement, sources, target):
    parser = LineageParser(parseable_statement(statement), dialect=DORIS_DIALECT)

    assert table_names(parser.source_tables) == sources
    assert table_names(parser.target_tables) == {target}


JOINED = "FROM om_verify.t_uniq u JOIN om_verify.t_types t ON u.user_id = t.k_id GROUP BY u.region"


@pytest.mark.parametrize(
    ("statement", "columns"),
    [
        pytest.param(
            f"INSERT INTO om_verify.t_target (region, total) SELECT u.region, SUM(t.c_dec) {JOINED}",
            ["om_verify.t_types.c_dec->om_verify.t_target.total", "om_verify.t_uniq.region->om_verify.t_target.region"],
            id="column_list",
        ),
        pytest.param(
            f"INSERT INTO om_verify.t_target WITH LABEL lbl_2 (region, total) SELECT u.region, SUM(t.c_dec) {JOINED}",
            ["om_verify.t_types.c_dec->om_verify.t_target.total", "om_verify.t_uniq.region->om_verify.t_target.region"],
            id="label",
        ),
        pytest.param(
            "WITH s AS (SELECT region, score FROM om_verify.t_uniq) "
            "INSERT INTO om_verify.t_target (region, total) SELECT region, SUM(score) FROM s GROUP BY region",
            ["om_verify.t_uniq.region->om_verify.t_target.region", "om_verify.t_uniq.score->om_verify.t_target.total"],
            id="leading_cte",
        ),
        pytest.param(
            "WITH c AS (SELECT region, score FROM om_verify.t_uniq)\n-- nightly load\n"
            "INSERT INTO om_verify.t_target (region, total) SELECT region, SUM(score) FROM c GROUP BY region",
            ["om_verify.t_uniq.region->om_verify.t_target.region", "om_verify.t_uniq.score->om_verify.t_target.total"],
            id="leading_cte_and_line_comment",
        ),
    ],
)
def test_doris_insert_with_a_column_list_links_every_column(statement, columns):
    parser = LineageParser(parseable_statement(statement), dialect=DORIS_DIALECT)

    assert sorted(f"{source}->{target}" for source, target in parser.column_lineage) == columns
