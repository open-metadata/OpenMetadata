# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

from __future__ import annotations

import sys
from types import SimpleNamespace

import pytest

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors.constraints import ConstraintRow
from smartmetadata_ingestion.connectors.mysql import (
    ColumnRow,
    CursorCatalogReader,
    MysqlSource,
    SchemaRow,
    SequenceCatalogReader,
    TableRow,
    ViewRow,
    _pymysql_connect,
)
from smartmetadata_ingestion.connectors.mysql_common import mysql_connect, system_schemas
from smartmetadata_ingestion.errors import WorkflowError
from smartmetadata_ingestion.records import (
    DatabaseRecord,
    DatabaseServiceRecord,
    SchemaRecord,
    TableRecord,
)


def _reader() -> SequenceCatalogReader:
    return SequenceCatalogReader(
        schemas=[
            SchemaRow("app"),
            SchemaRow("mysql"),
            SchemaRow("hidden"),
        ],
        tables=[
            TableRow("app", "orders", "BASE TABLE", "order rows"),
            TableRow("app", "orders_v", "VIEW"),
            TableRow("hidden", "secret", "BASE TABLE"),
        ],
        columns=[
            ColumnRow("app", "orders", "id", "int", 1, comment="pk"),
            ColumnRow("app", "orders", "email", "varchar", 2, 128),
            ColumnRow("app", "orders_v", "id", "int", 1),
        ],
        views=[
            ViewRow("app", "orders_v", "SELECT id FROM app.orders"),
        ],
    )


def test_mysql_source_emits_hierarchy() -> None:
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={
                "hostPort": "localhost:3306",
                "username": "u",
                "databaseName": "shop",
            },
            include_schemas=["app"],
        ),
        reader=_reader(),
    )
    records = list(source.produce())
    kinds = [record.kind for record in records]
    assert kinds == ["databaseService", "database", "schema", "table", "table"]
    service = records[0]
    assert isinstance(service, DatabaseServiceRecord)
    assert service.service_type == "Mysql"
    assert service.connection is not None
    assert service.connection["config"]["type"] == "Mysql"
    assert "authType" not in service.connection["config"]
    database = records[1]
    assert isinstance(database, DatabaseRecord)
    assert database.name == "shop"
    schema = records[2]
    assert isinstance(schema, SchemaRecord)
    assert schema.database == "oltp.shop"
    tables = [record for record in records if isinstance(record, TableRecord)]
    assert [table.name for table in tables] == ["orders", "orders_v"]
    assert tables[0].columns[0].data_type == "INT"
    assert tables[0].columns[1].data_type == "VARCHAR"
    assert tables[0].columns[1].data_length == 128
    assert tables[0].description == "order rows"
    assert tables[1].table_type == "View"


def test_mysql_database_schema_restricts_scan() -> None:
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseSchema": "app"},
        ),
        reader=_reader(),
    )
    names = [record.name for record in source.produce() if isinstance(record, SchemaRecord)]
    assert names == ["app"]


def test_mysql_database_schema_and_pipeline_pattern_both_apply() -> None:
    # Pin layering (D-L2a): databaseSchema restricts the candidates to
    # exactly one schema and the pipeline pattern filters on top —
    # neither overrides the other.
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseSchema": "app"},
            include_schemas=["hidden"],
        ),
        reader=_reader(),
    )
    names = [record.name for record in source.produce() if isinstance(record, SchemaRecord)]
    assert names == []


def test_mysql_database_schema_is_exact_not_prefix() -> None:
    reader = SequenceCatalogReader(
        schemas=[SchemaRow("app"), SchemaRow("app_backup")],
    )
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseSchema": "app"},
        ),
        reader=reader,
    )
    names = [record.name for record in source.produce() if isinstance(record, SchemaRecord)]
    assert names == ["app"]


def test_mysql_database_schema_and_pattern_agreeing_selects_schema() -> None:
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseSchema": "app"},
            include_schemas=["app"],
        ),
        reader=_reader(),
    )
    names = [record.name for record in source.produce() if isinstance(record, SchemaRecord)]
    assert names == ["app"]


# -- mysql.py 去硬排除（Bai 2026-11-19 裁“按照官方”）----------------------
# Pin 采集路径无硬排除：schema 枚举直取 inspector，过滤只按用户配置的
# schemaFilterPattern；pin 唯一的 SYSTEM_SCHEMAS（4 名、无 innodb）只用于
# 连接测试探查（connection.py:131,148,152）。产品原先的 _SYSTEM_SCHEMAS
#（5 名、含 innodb）在 _selected_schemas 里无条件并入排除，现已删除——
# 系统库是否采，只由用户配置决定。


def _system_schema_reader() -> SequenceCatalogReader:
    return SequenceCatalogReader(
        schemas=[
            SchemaRow("information_schema"),
            SchemaRow("mysql"),
            SchemaRow("performance_schema"),
            SchemaRow("sys"),
            SchemaRow("app"),
        ],
    )


def _produced_schema_names(source: MysqlSource) -> list[str]:
    return [record.name for record in source.produce() if isinstance(record, SchemaRecord)]


def test_mysql_system_schemas_returned_when_no_exclude_configured() -> None:
    # P-1: SourceConfig.exclude_schemas defaults to an empty list (pin
    # has no such default), so omitting the field returns every schema
    # including the system ones — no explicit exclude_schemas=[] needed.
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseName": "shop"},
        ),
        reader=_system_schema_reader(),
    )
    assert _produced_schema_names(source) == [
        "information_schema",
        "mysql",
        "performance_schema",
        "sys",
        "app",
    ]


def test_mysql_exclude_schemas_is_the_only_exclusion_for_system_schemas() -> None:
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseName": "shop"},
            exclude_schemas=["sys"],
        ),
        reader=_system_schema_reader(),
    )
    assert _produced_schema_names(source) == [
        "information_schema",
        "mysql",
        "performance_schema",
        "app",
    ]


def test_mysql_include_schemas_can_select_a_system_schema() -> None:
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseName": "shop"},
            include_schemas=["sys"],
        ),
        reader=_system_schema_reader(),
    )
    assert _produced_schema_names(source) == ["sys"]


def test_mysql_system_schemas_matches_pin() -> None:
    # B-2 收尾：采集路径的硬排除已由 #239 删除，但探查路径仍持有一份
    # 系统库集合（pin connection.py:131 亦有，4 名、无 innodb）。产品原先
    # 多 1 名 "innodb"（MySQL 并无此系统库）；收敛为 pin 的 4 名，集合
    # 本身保留——automations/mysql_checks.py:151（_resolve_schema）在
    # 未配 databaseSchema 时靠它自动选库探查，与 pin _resolve_schema 同构。
    assert system_schemas() == frozenset(
        {"information_schema", "mysql", "performance_schema", "sys"}
    )


def test_mysql_database_schema_can_target_a_system_schema() -> None:
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseSchema": "sys"},
        ),
        reader=_system_schema_reader(),
    )
    assert _produced_schema_names(source) == ["sys"]


def test_mysql_data_length_gated_by_mapped_type() -> None:
    # LONGTEXT/LONGBLOB report character_maximum_length 4294967295,
    # which overflows the server's Java Integer; only lengthed types
    # may carry a dataLength (ADR:2026-11-13-column-data-length-gate).
    reader = SequenceCatalogReader(
        schemas=[SchemaRow("app")],
        tables=[TableRow("app", "flows", "BASE TABLE")],
        columns=[
            ColumnRow("app", "flows", "payload", "longtext", 1, 4294967295),
            ColumnRow("app", "flows", "blob", "longblob", 2, 4294967295),
            ColumnRow("app", "flows", "name", "varchar", 3, 128),
            ColumnRow("app", "flows", "note", "varchar", 4),
        ],
        views=[],
    )
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseName": "shop"},
            include_schemas=["app"],
        ),
        reader=reader,
    )
    tables = [record for record in source.produce() if isinstance(record, TableRecord)]
    assert len(tables) == 1
    columns = tables[0].columns
    assert columns[0].data_type == "TEXT"
    assert columns[0].data_length is None
    assert columns[1].data_type == "LONGBLOB"
    assert columns[1].data_length is None
    assert columns[2].data_type == "VARCHAR"
    assert columns[2].data_length == 128
    assert columns[3].data_type == "VARCHAR"
    assert columns[3].data_length == 1


# -- P-11: regex FilterPattern matching -------------------------------------
# include/exclude tables are regexes (fullmatch, case-insensitive);
# excludes win; include_views=False drops views even when the pattern
# would match them.


def test_mysql_table_filter_pattern_matches_regex() -> None:
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseName": "shop"},
            include_schemas=["^app$"],
            include_tables=["^orders$"],
            include_views=True,
        ),
        reader=_reader(),
    )
    tables = [record for record in source.produce() if isinstance(record, TableRecord)]
    assert [table.name for table in tables] == ["orders"]


def test_mysql_include_views_false_drops_views() -> None:
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseName": "shop"},
            include_schemas=["app"],
            include_tables=[".*"],
            include_views=False,
        ),
        reader=_reader(),
    )
    tables = [record for record in source.produce() if isinstance(record, TableRecord)]
    assert [table.name for table in tables] == ["orders"]


def test_mysql_table_exclude_wins_over_include() -> None:
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={"databaseName": "shop"},
            include_schemas=["app"],
            include_tables=[".*"],
            exclude_tables=["^orders_v$"],
            include_views=True,
        ),
        reader=_reader(),
    )
    tables = [record for record in source.produce() if isinstance(record, TableRecord)]
    assert [table.name for table in tables] == ["orders"]


class FakeCursor:
    def __init__(self, rows):
        self.rows = rows
        self.sql = None
        self.params = None
        self.closed = False

    def execute(self, sql, params=()):
        self.sql = sql
        self.params = params

    def fetchall(self):
        return self.rows

    def close(self):
        self.closed = True


class FakeConnection:
    def __init__(self, cursor: FakeCursor):
        self._cursor = cursor

    def cursor(self):
        return self._cursor

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return None


def test_mysql_cursor_reader_uses_information_schema() -> None:
    cursor = FakeCursor([("app",)])
    reader = CursorCatalogReader(lambda: FakeConnection(cursor))
    assert [row.name for row in reader.list_schemas()] == ["app"]
    assert "information_schema.schemata" in cursor.sql
    cursor.rows = [("app", "orders", "BASE TABLE", "", None, None)]
    tables = reader.list_tables("app")
    assert tables[0].name == "orders"
    assert tables[0].created_ms is None
    assert tables[0].updated_ms is None
    assert "information_schema.tables" in cursor.sql
    cursor.rows = [("app", "orders", "id", "int", 1, None, "pk", "NO")]
    columns = reader.list_columns("app", "orders")
    assert columns[0].comment == "pk"
    assert columns[0].is_nullable is False
    cursor.rows = [("app", "orders_v", "SELECT 1")]
    assert reader.list_views()[0].name == "orders_v"
    assert cursor.closed is True


def test_mysql_live_connection_ignores_database_name(monkeypatch) -> None:
    # TEST-BUG RETARGET (D-L2b): pin's URL rule never puts databaseName
    # in the connection URL — it only names the OpenMetadata Database
    # entity. A databaseName-only config opens pymysql with no database.
    calls = []
    fake_pymysql = SimpleNamespace(connect=lambda **kwargs: calls.append(kwargs) or object())
    monkeypatch.setitem(sys.modules, "pymysql", fake_pymysql)

    connect = _pymysql_connect(
        {
            "hostPort": "localhost:3306",
            "username": "ingest",
            "password": "secret",
            "databaseName": "shop",
        }
    )
    connect()

    assert calls[0]["database"] is None


def test_mysql_live_connection_prefers_database_over_database_schema(monkeypatch) -> None:
    calls = []
    fake_pymysql = SimpleNamespace(connect=lambda **kwargs: calls.append(kwargs) or object())
    monkeypatch.setitem(sys.modules, "pymysql", fake_pymysql)

    connect = _pymysql_connect(
        {
            "hostPort": "localhost:3306",
            "username": "ingest",
            "password": "secret",
            "database": "db",
            "databaseSchema": "app",
            "databaseName": "shop",
        }
    )
    connect()

    assert calls[0]["database"] == "db"


def test_mysql_live_connection_falls_back_to_database_schema(monkeypatch) -> None:
    calls = []
    fake_pymysql = SimpleNamespace(connect=lambda **kwargs: calls.append(kwargs) or object())
    monkeypatch.setitem(sys.modules, "pymysql", fake_pymysql)

    connect = _pymysql_connect(
        {
            "hostPort": "localhost:3306",
            "username": "ingest",
            "password": "secret",
            "databaseSchema": "app",
            "databaseName": "shop",
        }
    )
    connect()

    assert calls[0]["database"] == "app"


def test_mysql_common_connect_prefers_database_over_database_schema(monkeypatch) -> None:
    calls = []
    fake_pymysql = SimpleNamespace(connect=lambda **kwargs: calls.append(kwargs) or object())
    monkeypatch.setitem(sys.modules, "pymysql", fake_pymysql)

    connect = mysql_connect(
        {
            "hostPort": "localhost:3306",
            "username": "ingest",
            "password": "secret",
            "database": "db",
            "databaseSchema": "app",
            "databaseName": "shop",
        }
    )
    connect()

    assert calls[0]["database"] == "db"


def test_mysql_common_connect_falls_back_to_database_schema(monkeypatch) -> None:
    calls = []
    fake_pymysql = SimpleNamespace(connect=lambda **kwargs: calls.append(kwargs) or object())
    monkeypatch.setitem(sys.modules, "pymysql", fake_pymysql)

    connect = mysql_connect(
        {
            "hostPort": "localhost:3306",
            "username": "ingest",
            "password": "secret",
            "databaseSchema": "app",
            "databaseName": "shop",
        }
    )
    connect()

    assert calls[0]["database"] == "app"


def test_mysql_common_connect_ignores_database_name(monkeypatch) -> None:
    calls = []
    fake_pymysql = SimpleNamespace(connect=lambda **kwargs: calls.append(kwargs) or object())
    monkeypatch.setitem(sys.modules, "pymysql", fake_pymysql)

    connect = mysql_connect(
        {
            "hostPort": "localhost:3306",
            "username": "ingest",
            "password": "secret",
            "databaseName": "shop",
        }
    )
    connect()

    assert calls[0]["database"] is None


def test_mysql_live_connection_uses_auth_type_password(monkeypatch) -> None:
    # The server returns authType-only connection configs; the source reader
    # must read the password the same way mysql_common.password_of does.
    # A top-level-only read sends an empty password and the catalog reads
    # fail with Access denied (1045) — found by the step-6 profiler gate.
    calls = []
    fake_pymysql = SimpleNamespace(connect=lambda **kwargs: calls.append(kwargs) or object())
    monkeypatch.setitem(sys.modules, "pymysql", fake_pymysql)

    connect = _pymysql_connect(
        {
            "hostPort": "localhost:3306",
            "username": "ingest",
            "authType": {"password": "from-auth-type"},
            "databaseName": "shop",
        }
    )
    connect()

    assert calls[0]["password"] == "from-auth-type"


def test_mysql_live_reader_requires_extra(monkeypatch) -> None:
    import builtins

    real_import = builtins.__import__

    def fake_import(name, *args, **kwargs):
        if name == "pymysql":
            raise ImportError("no pymysql")
        return real_import(name, *args, **kwargs)

    monkeypatch.setattr(builtins, "__import__", fake_import)
    with pytest.raises(WorkflowError, match="smartmetadata-ingestion\\[mysql\\]"):
        _pymysql_connect({"hostPort": "localhost:3306"})


from smartmetadata_ingestion.connectors.mysql_common import (
    ProfileStatRow as MyProfileStatRow,
    SampleRow as MySampleRow,
    SequenceProfileReader as MySequenceProfileReader,
    run_connection_test as my_run_connection_test,
)
from smartmetadata_ingestion.connectors.mysql_profiler import MysqlProfilerInterface, MysqlSampler
from smartmetadata_ingestion.connectors.mysql_quality import MysqlTestSuiteInterface
from smartmetadata_ingestion.connectors.mysql_usage import MysqlUsageSource
from smartmetadata_ingestion.connectors.mysql_data_diff import MysqlDataDiff, MysqlTableParameter
from smartmetadata_ingestion.records import ProfileRecord, TableQueryRecord


def _my_conn(**extra):
    base = {"hostPort": "localhost:3306", "username": "root", "password": "secret", "databaseName": "shop"}
    base.update(extra)
    return base


def test_mysql_common_connection_test_requires_fields() -> None:
    with pytest.raises(WorkflowError, match="hostPort"):
        my_run_connection_test({"username": "root"})
    # databaseName may or may not be required in mariadb-derived common — accept hostPort+username minimum
    steps = my_run_connection_test(_my_conn())
    assert "CheckHostPort" in steps


def test_mysql_profiler_sampler_quality_usage_data_diff(tmp_path) -> None:
    # ProfileReader signature from mariadb: profile_table(schema, table) without database
    reader = MySequenceProfileReader(
        stats=[MyProfileStatRow(None, row_count=5), MyProfileStatRow("id", null_count=0, distinct_count=5)],
        samples=[MySampleRow({"id": 1})],
    )
    profile = MysqlProfilerInterface(reader).profile(
        service="my", database="shop", schema="shop", table="orders", timestamp=1
    )
    assert isinstance(profile, ProfileRecord)
    assert MysqlSampler(reader).sample("shop", "orders", limit=1) == [{"id": 1}]
    assert MysqlTestSuiteInterface(execute=lambda e: True).run_test_case(
        test_case_fqn="tc", timestamp=1, expression="select 1"
    ).test_case_status == "Success"
    log_file = tmp_path / "query_log.csv"
    log_file.write_text(
        "query_text,user_name,start_time,end_time,duration,cost\n"
        "SELECT * FROM shop.orders,alice,2026-10-30 09:00:00.000,,5,\n",
        encoding="utf-8",
    )
    usage = MysqlUsageSource(
        SourceConfig(
            type="mysql-usage",
            service_name="my",
            connection=_my_conn(),
            query_log_file_path=str(log_file),
        ),
    )
    usage.prepare()
    events = list(usage.produce())
    assert len(events) == 1
    assert isinstance(events[0], TableQueryRecord)
    assert events[0].query == "SELECT * FROM shop.orders"
    param = MysqlTableParameter.build(_my_conn(), database="shop", schema="shop", table="orders", key_columns=["id"])
    assert param["dialect"] == "mysql"
    diff = MysqlDataDiff(fetch_keys=lambda side: [1] if side["table"] == "orders" else [1, 2])
    assert diff.compare(param, {**param, "table": "other"})["extraRight"] == 1


def test_mysql_source_holds_foreign_keys_back_from_create_requests() -> None:
    # ADR:2026-11-25-fk-deferral: the child sorts before its parent
    # (ORDER BY table_name), so under the old shape its create carried
    # the foreign key and the server rejected it whole. Now the create
    # carries no foreign key and the key waits for the post-scan patch.
    reader = SequenceCatalogReader(
        schemas=[SchemaRow("app")],
        tables=[
            TableRow("app", "a_orders", "BASE TABLE"),
            TableRow("app", "z_customers", "BASE TABLE"),
        ],
        columns=[
            ColumnRow("app", "a_orders", "customer_id", "int", 1),
            ColumnRow("app", "z_customers", "id", "int", 1, is_nullable=False),
            ColumnRow("app", "z_customers", "tenant", "varchar", 2, is_nullable=False),
        ],
        constraints=[
            ConstraintRow(
                schema_name="app",
                table_name="a_orders",
                constraint_name="a_orders_customer_fk",
                constraint_type="FOREIGN KEY",
                column_name="customer_id",
                ordinal_position=1,
                referred_schema="app",
                referred_table="z_customers",
                referred_column="id",
            ),
            ConstraintRow(
                schema_name="app",
                table_name="z_customers",
                constraint_name="z_customers_pkey",
                constraint_type="PRIMARY KEY",
                column_name="id",
                ordinal_position=1,
            ),
            ConstraintRow(
                schema_name="app",
                table_name="z_customers",
                constraint_name="z_customers_pkey",
                constraint_type="PRIMARY KEY",
                column_name="tenant",
                ordinal_position=2,
            ),
        ],
    )
    source = MysqlSource(
        SourceConfig(
            type="mysql",
            service_name="oltp",
            connection={
                "hostPort": "localhost:3306",
                "username": "u",
                "databaseName": "shop",
            },
            include_schemas=["app"],
        ),
        reader=reader,
    )
    tables = [record for record in source.produce() if isinstance(record, TableRecord)]
    # The child really does come first: the real reader orders by name.
    assert [table.name for table in tables] == ["a_orders", "z_customers"]
    assert tables[0].table_constraints == []
    # A non-foreign constraint is untouched by the deferral.
    assert [item.constraint_type for item in tables[1].table_constraints] == [
        "PRIMARY_KEY"
    ]
    assert tables[1].table_constraints[0].columns == ["id", "tenant"]
    deferred = source.deferred_table_constraints()
    assert len(deferred) == 1
    assert deferred[0].table_fqn == "oltp.shop.app.a_orders"
    assert [item.constraint_type for item in deferred[0].constraints] == [
        "FOREIGN_KEY"
    ]
    assert deferred[0].constraints[0].columns == ["customer_id"]
    assert deferred[0].constraints[0].referred_columns == [
        "oltp.shop.app.z_customers.id"
    ]
