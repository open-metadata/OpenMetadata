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
Test ometa to orm converter
"""

from datetime import datetime
from decimal import Decimal
from unittest.mock import patch
from uuid import UUID

import sqlalchemy
from pytest import mark, raises
from snowflake.sqlalchemy import dialect as snowflake_dialect
from sqlalchemy.dialects import mysql
from sqlalchemy.dialects.mysql.pymysql import MySQLDialect_pymysql

from metadata.generated.schema.configuration.profilerConfiguration import ProfilerConfiguration
from metadata.generated.schema.entity.data.table import Column, DataType, Table
from metadata.generated.schema.entity.services.databaseService import (
    DatabaseServiceType,
)
from metadata.ingestion.source import sqa_types
from metadata.profiler.metrics.core import add_props
from metadata.profiler.metrics.registry import Metrics
from metadata.profiler.metrics.static.column_names import ColumnNames
from metadata.profiler.metrics.static.max import Max
from metadata.profiler.metrics.static.mean import Mean
from metadata.profiler.metrics.static.min import Min
from metadata.profiler.metrics.static.stddev import StdDev
from metadata.profiler.metrics.static.sum import Sum
from metadata.profiler.metrics.window.first_quartile import FirstQuartile
from metadata.profiler.metrics.window.median import Median
from metadata.profiler.metrics.window.third_quartile import ThirdQuartile
from metadata.profiler.orm.converter.azuresql.converter import AzureSqlMapTypes
from metadata.profiler.orm.converter.base import _safe_orm_attr, build_orm_col, ometa_to_sqa_orm
from metadata.profiler.orm.converter.common import CommonMapTypes
from metadata.profiler.orm.converter.converter_registry import converter_registry
from metadata.profiler.orm.converter.mssql.converter import MssqlMapTypes
from metadata.profiler.orm.registry import NOT_COMPUTE, CustomTypes, is_enum, is_quantifiable
from metadata.profiler.orm.types import custom_xml
from metadata.profiler.processor.metric_filter import MetricFilter


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
@mark.parametrize(
    "column_definition, table_name",
    [
        (
            [
                (
                    "CaseSensitive",
                    DataType.STRING,
                ),
                ("UPPER_CASE", DataType.INT),
            ],
            "table_1",
        ),
        (
            [
                (
                    "all_lower_case",
                    DataType.STRING,
                ),
                ("lower_case", DataType.INT),
            ],
            "table_2",
        ),
    ],
)
def test_snowflake_case_sensitive_orm(mock_schema, mock_database, column_definition, table_name):
    """Test that snowflake case sensitive orm table
    are enforced correctly
    """
    columns = [
        Column(
            name=name,
            dataType=type,
        )
        for name, type in column_definition
    ]

    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name=table_name,
        columns=columns,
        serviceType=DatabaseServiceType.Snowflake,
    )

    orm_table = ometa_to_sqa_orm(table, None)

    assert orm_table.__table_args__.get("quote")
    assert [name.lower() for name, _ in column_definition] == orm_table.__table__.columns.keys()
    assert orm_table.__tablename__ == table_name
    assert orm_table.__table_args__["schema"] == "schema"
    for name, _ in column_definition:
        assert hasattr(orm_table, name)


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
def test_columns_differing_only_in_case(mock_schema, mock_database):
    """Snowflake allows columns that only differ in their casing. We lowercase the
    SQA column key, so such columns used to collide and get dropped from the ORM
    table, making the mapper fail with `column ... is not represented in the
    mapper's table`.
    """
    column_definition = [
        ("id_hotel", DataType.STRING),
        ("Hotel_region", DataType.STRING),
        ("HOTEL_REGION", DataType.STRING),
    ]

    columns = [Column(name=name, dataType=data_type) for name, data_type in column_definition]

    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name="duplicate_case_table",
        columns=columns,
        serviceType=DatabaseServiceType.Snowflake,
    )

    orm_table = ometa_to_sqa_orm(table, None)

    # Both case variants are mapped, and the original names are kept
    assert [name for name, _ in column_definition] == [col.name for col in orm_table.__table__.columns]
    # Only the non-ambiguous column can be safely keyed by its lowercase name
    assert orm_table.__table__.columns.keys() == ["id_hotel", "Hotel_region", "HOTEL_REGION"]
    for name, _ in column_definition:
        assert hasattr(orm_table, name)


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="lowercase_schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="DATABASE")
def test_snowflake_lowercase_schema_is_quoted(mock_schema, mock_database):
    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name="ALBUM",
        columns=[Column(name="ID", dataType=DataType.INT)],
        serviceType=DatabaseServiceType.Snowflake,
    )

    orm_table = ometa_to_sqa_orm(table, None)

    compiled_query = str(sqlalchemy.select(orm_table).compile(dialect=snowflake_dialect()))
    assert 'FROM "lowercase_schema"."ALBUM"' in compiled_query


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
def test_metadata_column(mock_schema, mock_database):
    """Test that snowflake case sensitive orm table
    are enforced correctly
    """
    table_name = "foo"
    column_definition = [
        (
            "foo",
            DataType.STRING,
        ),
        ("metadata", DataType.INT),
    ]

    columns = [
        Column(
            name=name,
            dataType=type,
        )
        for name, type in column_definition
    ]

    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name=table_name,
        columns=columns,
        serviceType=DatabaseServiceType.BigQuery,
    )

    orm_table = ometa_to_sqa_orm(table, None)

    assert not orm_table.__table_args__.get("quote")
    assert [name.lower() for name, _ in column_definition] == orm_table.__table__.columns.keys()
    assert orm_table.__tablename__ == table_name
    assert orm_table.__table_args__["schema"] == "schema"
    for name, _ in column_definition:
        assert hasattr(orm_table, name)


def test_is_enum_recognizes_sqlalchemy_and_openmetadata_column_types():
    assert is_enum(sqlalchemy.Enum("open", "closed"))
    assert is_enum(sqlalchemy.Enum(DataType))
    assert is_enum(DataType.ENUM)
    assert not is_enum(sqlalchemy.String())
    assert not is_enum(DataType.STRING)


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
@mark.parametrize(
    "service_type, table_name",
    [
        (DatabaseServiceType.Mssql, "mssql_money_and_bit_table"),
        (DatabaseServiceType.AzureSQL, "azuresql_money_and_bit_table"),
    ],
)
def test_money_and_bit_types_are_mapped(mock_schema, mock_database, service_type, table_name):
    """MONEY and BIT columns (e.g. from MSSQL) must resolve to a concrete SQLAlchemy
    type instead of falling back to CustomTypes.UNDETERMINED, which skips profiling
    and renders sample data as the literal string "OPENMETADATA_UNDETERMIND[value]".

    Each case needs its own table name: ometa_to_sqa_orm keys the generated declarative
    class on it, so reusing one collides in the shared registry.
    """
    column_definition = [
        ("amount", DataType.MONEY),
        ("flag", DataType.BIT),
    ]

    columns = [Column(name=name, dataType=data_type) for name, data_type in column_definition]

    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name=table_name,
        columns=columns,
        serviceType=service_type,
    )

    orm_table = ometa_to_sqa_orm(table, None)

    undetermined_type = CustomTypes.UNDETERMINED.value
    amount_type = orm_table.__table__.columns["amount"].type
    flag_type = orm_table.__table__.columns["flag"].type

    assert not isinstance(amount_type, undetermined_type)
    assert isinstance(amount_type, sqlalchemy.NUMERIC)
    assert not isinstance(flag_type, undetermined_type)
    assert isinstance(flag_type, sqlalchemy.BOOLEAN)


@mark.parametrize("mapper", [MssqlMapTypes, AzureSqlMapTypes])
def test_money_and_bit_reverse_map(mapper):
    reverse_map = mapper.map_sqa_to_om_types()
    money_type = mapper().map_types(Column(name="amount", dataType=DataType.MONEY), None)
    bit_type = mapper().map_types(Column(name="flag", dataType=DataType.BIT), None)

    assert reverse_map[money_type] == {DataType.MONEY}
    assert reverse_map[bit_type] == {DataType.BIT}
    assert reverse_map[sqlalchemy.NUMERIC] == {DataType.NUMBER, DataType.NUMERIC}
    assert reverse_map[sqlalchemy.BOOLEAN] == {DataType.BOOLEAN}


@mark.parametrize("service_type", [DatabaseServiceType.Mssql, DatabaseServiceType.AzureSQL])
@mark.parametrize(
    "configured_type,other_type",
    [
        (DataType.MONEY, DataType.NUMBER),
        (DataType.MONEY, DataType.NUMERIC),
        (DataType.NUMBER, DataType.MONEY),
        (DataType.NUMERIC, DataType.MONEY),
        (DataType.BIT, DataType.BOOLEAN),
        (DataType.BOOLEAN, DataType.BIT),
    ],
)
@mark.parametrize("rule,expected", [({"disabled": True}, []), ({"metrics": ["nullCount"]}, [Metrics.nullCount.value])])
def test_money_and_bit_metric_rules_are_independent(service_type, configured_type, other_type, rule, expected):
    metrics = (Metrics.nullCount.value, Metrics.distinctCount.value)
    metric_filter = MetricFilter(
        metrics=metrics,
        global_profiler_config=ProfilerConfiguration(metricConfiguration=[{"dataType": configured_type, **rule}]),
        metrics_registry=Metrics,
    )
    configured_column = build_orm_col(0, Column(name="configured", dataType=configured_type), service_type)
    other_column = build_orm_col(1, Column(name="other", dataType=other_type), service_type)

    assert (
        metric_filter.filter_column_metrics_from_global_config(list(metrics), configured_column, service_type)
        == expected
    )
    assert metric_filter.filter_column_metrics_from_global_config(list(metrics), other_column, service_type) == list(
        metrics
    )


def test_money_and_bit_stay_out_of_the_common_mapper():
    """These are T-SQL types: mapping them on CommonMapTypes would apply them to every
    connector, including ones where BIT is a bit-string rather than a boolean.
    """
    assert DataType.MONEY not in CommonMapTypes._TYPE_MAP
    assert DataType.BIT not in CommonMapTypes._TYPE_MAP

    common_reverse_map = CommonMapTypes.map_sqa_to_om_types()
    assert DataType.MONEY not in common_reverse_map[sqlalchemy.NUMERIC]
    assert DataType.BIT not in common_reverse_map[sqlalchemy.BOOLEAN]


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
def test_dunder_prefixed_columns_are_mapped(mock_schema, mock_database):
    """Columns whose names begin with __ or _sa_ are filtered by SQLAlchemy 2.x's
    declarative scan and silently dropped from the mapped Table.  When the dropped
    column is the first one it also carries the synthetic primary key, causing a hard
    mapper error (see #32508).  ometa_to_sqa_orm must remap such names to a safe
    class-attribute key so every column reaches the ORM table.
    """
    column_definition = [
        ("__hevo_id", DataType.STRING),  # dunder prefix — is the PK, must not be dropped
        ("normal_col", DataType.INT),
        ("_sa_special", DataType.STRING),  # _sa_ prefix — also filtered by SQLAlchemy
    ]

    columns = [Column(name=name, dataType=data_type) for name, data_type in column_definition]

    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name="dunder_test_table",
        columns=columns,
        serviceType=DatabaseServiceType.BigQuery,
    )

    orm_table = ometa_to_sqa_orm(table, None)

    # Every column must appear in the underlying Table under its original name
    assert [col.name for col in orm_table.__table__.columns] == [name for name, _ in column_definition]
    with sqlalchemy.create_engine("sqlite://").connect() as connection:
        reported_names = connection.execute(
            sqlalchemy.select(add_props(table=orm_table)(ColumnNames)().fn())
        ).scalar_one()
    assert reported_names.split(",") == [name for name, _ in column_definition]
    # The first column (dunder-prefixed) must be the primary key
    pk_cols = list(orm_table.__table__.primary_key)
    assert len(pk_cols) == 1
    assert pk_cols[0].name == "__hevo_id"


def test_safe_orm_attr_collision_between_normal_and_remapped_dunder():
    """A normal column named exactly like a remapped dunder key must not collide.

    If a table has both ``__hevo_id`` (remapped to ``om_col___hevo_id``) and a
    real column literally named ``om_col___hevo_id``, _safe_orm_attr must yield
    distinct keys for both so neither column is silently overwritten.
    """
    existing: set = set()

    # The real column arrives first and claims "om_col___hevo_id".
    real_key = _safe_orm_attr("om_col___hevo_id", existing)
    existing.add(real_key)
    assert real_key == "om_col___hevo_id"

    # The dunder column is remapped — its initial candidate collides, so it
    # must get an extra underscore suffix.
    dunder_key = _safe_orm_attr("__hevo_id", existing)
    existing.add(dunder_key)
    assert dunder_key == "om_col___hevo_id_"

    # Both keys are distinct — no column was silently overwritten.
    assert real_key != dunder_key


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
@mark.parametrize(
    "service_type, table_name",
    [
        (DatabaseServiceType.Mssql, "mssql_xml_table"),
        (DatabaseServiceType.Postgres, "postgres_xml_table"),
    ],
)
def test_xml_columns_are_mapped(mock_schema, mock_database, service_type, table_name):
    """An XML column holds a text document every driver returns as a string, but it had
    no entry in the type map, so it fell back to CustomTypes.UNDETERMINED and its sample
    data persisted as the literal "OPENMETADATA_UNDETERMIND[<root/>]" instead of the
    document (found by the MSSQL CLI E2E v2 suite).

    It maps to a TEXT subclass rather than TEXT itself: `NOT_COMPUTE` matches on the ORM
    type's class name, so plain TEXT would have started running distinct/unique/histogram
    metrics on a type most dialects cannot group or compare.
    """
    columns = [Column(name="payload", dataType=DataType.XML)]

    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name=table_name,
        columns=columns,
        serviceType=service_type,
    )

    orm_table = ometa_to_sqa_orm(table, None)

    payload_type = orm_table.__table__.columns["payload"].type
    assert not isinstance(payload_type, CustomTypes.UNDETERMINED.value)
    assert isinstance(payload_type, sqlalchemy.TEXT)
    # core._prepare_column_metrics and UniqueCount both gate on this name.
    assert type(payload_type).__name__ in NOT_COMPUTE


def test_xml_reverse_map_stays_separate_from_text():
    """metric_filter picks a column's metrics off the reverse map, so XML needs its own
    entry: sharing TEXT's would apply an XML metric configuration to every TEXT column.
    """
    reverse_map = CommonMapTypes.map_sqa_to_om_types()

    assert reverse_map[custom_xml.XML] == {DataType.XML}
    assert reverse_map[sqlalchemy.TEXT] == {DataType.TEXT, DataType.MEDIUMTEXT}


def test_catalog_enum_reads_labels_without_disabling_sqlalchemy_validation():
    status = build_orm_col(1, Column(name="status", dataType=DataType.ENUM), DatabaseServiceType.Postgres)
    query = sqlalchemy.text("SELECT 'active' AS status UNION ALL SELECT NULL")

    with sqlalchemy.create_engine("sqlite://").connect() as connection:
        assert connection.scalars(query.columns(status)).all() == ["active", None]
        with raises(LookupError, match="active"):
            connection.scalars(query.columns(status=sqlalchemy.Enum("inactive"))).all()

    assert CommonMapTypes.map_sqa_to_om_types()[type(status.type)] == {DataType.ENUM}


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
@mark.parametrize(
    "service_type, table_name",
    [
        (DatabaseServiceType.Postgres, "postgres_geometry_table"),
        (DatabaseServiceType.Mysql, "mysql_geometry_table"),
        (DatabaseServiceType.Mssql, "mssql_geometry_table"),
        (DatabaseServiceType.AzureSQL, "azuresql_geometry_table"),
    ],
)
def test_geometry_columns_are_mapped(mock_schema, mock_database, service_type, table_name):
    """A geometry column had no entry in the type map, so its sample data persisted as
    "OPENMETADATA_UNDETERMIND[<wkb hex>]" (#33157). It must map to a type that decodes
    WKB while `NOT_COMPUTE` still skips its metrics by class name.
    """
    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name=table_name,
        columns=[Column(name="shape", dataType=DataType.GEOMETRY)],
        serviceType=service_type,
    )

    orm_table = ometa_to_sqa_orm(table, None)

    shape_type = orm_table.__table__.columns["shape"].type
    assert isinstance(shape_type, CustomTypes.GEOMETRY.value)
    assert not isinstance(shape_type, CustomTypes.UNDETERMINED.value)
    assert type(shape_type).__name__ in NOT_COMPUTE


def test_redshift_mapper_does_not_leak_geometry_into_other_dialects():
    """The Redshift mapper used to update the shared CommonMapTypes._TYPE_MAP on init,
    remapping geometry to a bare string for every dialect built afterwards."""
    from sqlalchemy_redshift.dialect import GEOMETRY

    from metadata.profiler.orm.converter.redshift.converter import RedshiftMapTypes

    redshift_mapper = RedshiftMapTypes()
    geometry_col = Column(name="shape", dataType=DataType.GEOMETRY)

    assert CommonMapTypes().return_custom_type(geometry_col, DatabaseServiceType.Postgres) is CustomTypes.GEOMETRY.value
    assert redshift_mapper.return_custom_type(geometry_col, DatabaseServiceType.Redshift) is GEOMETRY


@mark.parametrize("data_type", [DataType.VARBINARY, DataType.BINARY])
def test_redshift_binary_columns_read_hex_text(data_type):
    """psycopg2 returns Redshift VARBYTE as hex text such as '616263', which the bytes-only
    HexByteString rejected, failing every table with such a column in the sampler."""
    from metadata.profiler.orm.converter.redshift.converter import RedshiftMapTypes
    from metadata.profiler.orm.types.custom_hex_byte_string import HexTextByteString

    column = Column(name="payload", dataType=data_type)

    assert RedshiftMapTypes().return_custom_type(column, DatabaseServiceType.Redshift) is HexTextByteString
    assert CommonMapTypes().return_custom_type(column, DatabaseServiceType.Postgres) is CustomTypes.BYTES.value


def test_hex_text_byte_string_decodes_hex_text_and_bytes_alike():
    from metadata.profiler.orm.types.custom_hex_byte_string import HexTextByteString

    decoder = HexTextByteString()

    assert decoder.process_result_value("616263", None) == "abc"
    assert decoder.process_result_value(b"abc", None) == "abc"
    assert decoder.process_result_value(None, None) is None


def test_redshift_super_samples_as_documents():
    """SUPER had no profiler type, so its samples persisted as "OPENMETADATA_UNDETERMIND[<json>]"."""
    from metadata.profiler.orm.converter.redshift.converter import RedshiftMapTypes
    from metadata.profiler.orm.types.redshift_super import RedshiftSuper

    column = Column(name="payload", dataType=DataType.SUPER)
    super_type = RedshiftMapTypes().return_custom_type(column, DatabaseServiceType.Redshift)

    def parse(value):
        return super_type().process_result_value(value, None)

    assert super_type is RedshiftSuper
    assert RedshiftSuper.__name__ in NOT_COMPUTE
    assert parse('{"kind":"fixture","count":2}') == {"kind": "fixture", "count": 2}
    assert parse("[1,2]") == [1, 2]
    assert parse("not json") == "not json"
    assert parse(None) is None


def test_mariadb_mapper_does_not_leak_time_override_into_other_dialects():
    """The MariaDB mapper used to update the shared CommonMapTypes._TYPE_MAP on init,
    remapping TIME to CustomTime for every dialect built afterwards (BigQuery, Redshift,
    Snowflake, ClickZetta and every service hitting the ``defaultdict`` fallback, e.g.
    MySQL, Databricks). It must now own a private copy of the map."""
    from metadata.profiler.orm.converter.mariadb.converter import MariaDBMapTypes

    time_col = Column(name="opened_at", dataType=DataType.TIME)

    # Instantiating MariaDBMapTypes used to mutate CommonMapTypes._TYPE_MAP in place.
    mariadb_mapper = MariaDBMapTypes()

    # MariaDB itself keeps the TIME override ...
    assert mariadb_mapper.return_custom_type(time_col, DatabaseServiceType.MariaDB) is CustomTypes.TIME.value
    # ... and the base map (and every shared-map dialect) is untouched.
    assert CommonMapTypes._TYPE_MAP[DataType.TIME] is sqlalchemy.TIME
    assert CommonMapTypes().return_custom_type(time_col, DatabaseServiceType.BigQuery) is sqlalchemy.TIME
    assert CommonMapTypes().return_custom_type(time_col, DatabaseServiceType.Snowflake) is sqlalchemy.TIME
    assert CommonMapTypes().return_custom_type(time_col, DatabaseServiceType.Mysql) is sqlalchemy.TIME
    # The MariaDB map is a distinct object, so the parent dict cannot be mutated through it.
    assert MariaDBMapTypes._TYPE_MAP is not CommonMapTypes._TYPE_MAP


def test_mariadb_metric_filter_lookup_finds_time_config_for_custom_time_column():
    """Reproduces the exact lookup from ``metric_filter.filter_column_metrics_from_global_config``:
    ``converter_registry[service_type].map_sqa_to_om_types().get(column.type.__class__)``.
    A MariaDB TIME column's ORM type is an instance of CustomTime, so the lookup must
    resolve to {DataType.TIME} (not None) or a global metricConfiguration for TIME is
    silently ignored (the original bug)."""
    from metadata.profiler.orm.types.custom_time import CustomTime

    mapper = converter_registry[DatabaseServiceType.MariaDB]
    sqa_to_om_types = mapper.map_sqa_to_om_types()

    # A MariaDB TIME column built by the ORM is an instance of CustomTime
    time_column = sqlalchemy.Column("opened_at", CustomTime())
    om_data_types = sqa_to_om_types.get(time_column.type.__class__)

    assert om_data_types == {DataType.TIME}


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
def test_mariadb_time_override_does_not_leak_to_subsequent_orm_builds(mock_schema, mock_database):
    """Building a MariaDB ORM table must not poison the shared CommonMapTypes._TYPE_MAP
    so that a subsequently built non-MariaDB TIME column still uses sqlalchemy.TIME (not
    CustomTime). This mirrors the data-quality logical test suite path where multiple
    services are processed in one process and the connection is swapped per table.

    Each table needs its own name: ometa_to_sqa_orm keys the generated declarative class
    on it, so reusing one collides in the shared registry.
    """
    from metadata.profiler.orm.converter.mariadb.converter import MariaDBMapTypes

    mariadb_table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name="mariadb_time_table",
        columns=[
            Column(name="id", dataType=DataType.INT),
            Column(name="opened_at", dataType=DataType.TIME),
        ],
        serviceType=DatabaseServiceType.MariaDB,
    )
    mariadb_orm = ometa_to_sqa_orm(mariadb_table, None)

    mariadb_time_type = mariadb_orm.__table__.columns["opened_at"].type
    assert isinstance(mariadb_time_type, CustomTypes.TIME.value)

    # A later BigQuery TIME column must still be sqlalchemy.TIME, not CustomTime.
    bigquery_table = Table(
        id=UUID("2f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name="bigquery_time_table",
        columns=[
            Column(name="id", dataType=DataType.INT),
            Column(name="opened_at", dataType=DataType.TIME),
        ],
        serviceType=DatabaseServiceType.BigQuery,
    )
    bigquery_orm = ometa_to_sqa_orm(bigquery_table, None)

    bigquery_time_type = bigquery_orm.__table__.columns["opened_at"].type
    assert isinstance(bigquery_time_type, sqlalchemy.TIME)
    assert not isinstance(bigquery_time_type, CustomTypes.TIME.value)

    # The MariaDB mapper's own map is still correct after the cross-dialect build.
    assert MariaDBMapTypes._TYPE_MAP[DataType.TIME] is CustomTypes.TIME.value


def test_snowflake_mapper_preserves_shared_type_map_values():
    """Snowflake mapper construction preserves shared mapping contents and the
    inherited BINARY mapping.
    """
    from metadata.profiler.orm.converter.snowflake.converter import SnowflakeMapTypes

    snapshot = dict(CommonMapTypes._TYPE_MAP)

    SnowflakeMapTypes()

    assert snapshot == CommonMapTypes._TYPE_MAP
    assert CommonMapTypes._TYPE_MAP[DataType.BINARY] is CustomTypes.BYTES.value


def test_geometry_reverse_map_stays_separate_from_geography():
    reverse_map = CommonMapTypes.map_sqa_to_om_types()

    assert reverse_map[CustomTypes.GEOMETRY.value] == {DataType.GEOMETRY}
    assert reverse_map[sqa_types.SQASGeography] == {DataType.GEOGRAPHY}


@mark.parametrize(
    "array_data_type, expected_item_type",
    [
        (DataType.STRING, sqlalchemy.String),
        (DataType.UNKNOWN, sqlalchemy.types.NullType),
        (None, sqlalchemy.types.NullType),
    ],
)
def test_map_array_types(array_data_type, expected_item_type):
    """Array columns map to a one-dimensional array of their element type; an
    unmapped element type is left untyped, since SQLAlchemy needs one to build an ARRAY.
    """
    col = Column(name="tags", dataType=DataType.ARRAY, arrayDataType=array_data_type)

    sqa_type = build_orm_col(0, col, DatabaseServiceType.Clickhouse).type

    assert isinstance(sqa_type, sqlalchemy.types.TypeDecorator)
    assert isinstance(sqa_type.impl, sqlalchemy.ARRAY)
    assert isinstance(sqa_type.impl.item_type, expected_item_type)
    assert sqa_type.impl.dimensions is None


@mark.parametrize(
    "data_type_display, expected_item_type, expected_dimensions",
    [
        ("array<array<string>>", sqlalchemy.String, 2),
        ("Array(Array(String))", sqlalchemy.String, 2),
        ("array<array<array<int>>>", sqlalchemy.INT, 3),
        ("array<array<nullable<string>>>", sqlalchemy.String, 2),
        ("array<array<lowcardinality<string>>>", sqlalchemy.String, 2),
        ("Nullable(Array(Array(String)))", sqlalchemy.String, 2),
        (" Array ( Array ( String ) ) ", sqlalchemy.String, 2),
        ("array<\narray<array<int>>>\n", sqlalchemy.INT, 3),
        ("Array(Array(Decimal(18, 2)))", sqlalchemy.DECIMAL, 2),
        ("Array(Array(Enum8(')' = 1, '<' = 2)))", sqlalchemy.types.NullType, 2),
        ("Array(Array(Enum8('it''s >' = 1)))", sqlalchemy.types.NullType, 2),
        (r"Array(Array(Enum8('it\'s >' = 1)))", sqlalchemy.types.NullType, 2),
        ("array<array<not_a_type>>", sqlalchemy.types.NullType, 2),
        (None, sqlalchemy.types.NullType, None),
        ("", sqlalchemy.types.NullType, None),
        ("array", sqlalchemy.types.NullType, None),
        ("array<string>", sqlalchemy.types.NullType, None),
    ],
)
@mark.parametrize(
    "service_type",
    [
        DatabaseServiceType.Clickhouse,
        DatabaseServiceType.Trino,
        DatabaseServiceType.Databricks,
        DatabaseServiceType.Athena,
    ],
)
def test_map_nested_array_types(data_type_display, expected_item_type, expected_dimensions, service_type):
    """SQLAlchemy does not nest ARRAY types (e.g. ClickHouse `Array(Array(String))`), so
    a nested array maps to ARRAY(base_type, dimensions=N), with the depth and base type
    read from `dataTypeDisplay`. A base type that cannot be resolved is left untyped.
    """
    col = Column(
        name="tags",
        dataType=DataType.ARRAY,
        arrayDataType=DataType.ARRAY,
        dataTypeDisplay=data_type_display,
    )

    sqa_type = converter_registry[service_type]().map_types(col, service_type)

    assert isinstance(sqa_type.impl.item_type, expected_item_type)
    assert sqa_type.impl.dimensions == expected_dimensions


@mark.parametrize(
    "data_type_display",
    [
        "array<array<string)>",
        "array(array(string>>",
        "array<array<string>",
        "array<array<string>>>",
        "array<array<string>>,array<int>",
        "array<array<string>,array<int>>",
        "array<array<string,int>>",
        "array<array<nullable<string,int>>>",
        "array<array<>>",
        "array<array<   >>",
        "array<array<string>> trailing",
        "Array(Array(Enum8('unterminated = 1)))",
    ],
)
def test_map_malformed_nested_array_types_remains_untyped(data_type_display):
    col = Column(
        name="tags",
        dataType=DataType.ARRAY,
        arrayDataType=DataType.ARRAY,
        dataTypeDisplay=data_type_display,
    )

    sqa_type = CommonMapTypes().map_types(col, DatabaseServiceType.Clickhouse)

    assert isinstance(sqa_type.impl.item_type, sqlalchemy.types.NullType)
    assert sqa_type.impl.dimensions is None


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
@mark.parametrize(
    "data_type_display, table_name",
    [
        ("array<array<string>>", "nested_array_repro"),
        (None, "nested_array_missing_display"),
        ("array<array<string)>", "nested_array_malformed_display"),
    ],
)
def test_table_with_nested_array_column_builds_orm(mock_schema, mock_database, data_type_display, table_name):
    """A table with a nested array column must still build an ORM, so tests and
    the profiler can run on its other columns."""
    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name=table_name,
        columns=[
            Column(name="id", dataType=DataType.BIGINT),
            Column(
                name="tags",
                dataType=DataType.ARRAY,
                arrayDataType=DataType.ARRAY,
                dataTypeDisplay=data_type_display,
            ),
        ],
        serviceType=DatabaseServiceType.Clickhouse,
    )

    orm_table = ometa_to_sqa_orm(table, None)

    assert orm_table.__table__.columns.keys() == ["id", "tags"]


@mark.parametrize("service_type", [DatabaseServiceType.Mssql, DatabaseServiceType.AzureSQL])
@mark.parametrize("table_type", ["Regular", "View"])
@mark.parametrize(
    "schema_name, sql_schema",
    [
        ("sales.archive", "[sales.archive]"),
        ("sales.archive.history", "[sales.archive.history]"),
        ("sales].archive", "[sales]].archive]"),
        ("sales[archive]", "[sales[archive]]]"),
        ("dbo", "[dbo]"),
    ],
)
def test_literal_tsql_schema_qualification(service_type, table_type, schema_name, sql_schema):
    from sqlalchemy.dialects.mssql import dialect

    from metadata.profiler.processor.runner import QueryRunner

    table, metadata = _catalog_table(service_type, schema_name, table_type)
    orm = ometa_to_sqa_orm(table, metadata, sqlalchemy.MetaData())
    statement = sqlalchemy.select(orm.id)

    assert str(statement.compile(dialect=dialect())) == f"SELECT {sql_schema}.orders.id \nFROM {sql_schema}.orders"
    runner = QueryRunner(session=None, dataset=orm, raw_dataset=orm)
    assert runner.schema_name == schema_name


def _catalog_table(service_type, schema_name, table_type="Regular", database_name="catalog"):
    from unittest.mock import MagicMock

    from metadata.generated.schema.entity.data.database import Database
    from metadata.generated.schema.entity.data.databaseSchema import DatabaseSchema
    from metadata.ingestion.ometa.ometa_api import OpenMetadata

    database = Database(id=UUID(int=1), name=database_name, service={"id": str(UUID(int=2)), "type": "databaseService"})
    schema = DatabaseSchema(
        id=UUID(int=3),
        name=schema_name,
        service=database.service,
        database={"id": str(database.id.root), "type": "database"},
    )
    table = Table(
        id=UUID(int=4),
        name="orders",
        columns=[Column(name="id", dataType=DataType.INT)],
        serviceType=service_type,
        tableType=table_type,
        database={"id": str(database.id.root), "type": "database"},
        databaseSchema={"id": str(schema.id.root), "type": "databaseSchema"},
    )
    metadata = MagicMock(spec=OpenMetadata)
    metadata.get_by_id.side_effect = lambda *, entity, entity_id, nullable: {
        Database: database,
        DatabaseSchema: schema,
    }[entity]
    return table, metadata


@mark.parametrize(
    "registry, database_name, expected_columns",
    [(None, "other", ["id", "new_field"]), (sqlalchemy.MetaData(), "catalog", ["id"])],
)
def test_orm_mappings_keep_independent_columns(registry, database_name, expected_columns):
    table, metadata = _catalog_table(DatabaseServiceType.Postgres, "public")
    table.columns.append(Column(name="old_field", dataType=DataType.STRING))
    first = ometa_to_sqa_orm(table, metadata, registry)

    updated, metadata = _catalog_table(DatabaseServiceType.Postgres, "public", database_name=database_name)
    updated.columns = [Column(name=name, dataType=DataType.INT) for name in expected_columns]
    second = ometa_to_sqa_orm(updated, metadata, registry)

    assert second.__table__.columns.keys() == expected_columns
    assert first.__table__.columns.keys() == ["id", "old_field"]
    if registry is not None:
        assert registry.tables["public.orders"] is second.__table__


@mark.parametrize(
    "service_type, schema_name, expected_schema",
    [
        (DatabaseServiceType.Postgres, "sales.archive", '"sales.archive"'),
        (DatabaseServiceType.Trino, "catalog.sales", '"catalog.sales"'),
        (DatabaseServiceType.Snowflake, "MixedCase", '"MixedCase"'),
        (DatabaseServiceType.Snowflake, "UPPERCASE", '"UPPERCASE"'),
    ],
)
def test_schema_quoting_preserves_other_dialect_defaults(service_type, schema_name, expected_schema):
    from sqlalchemy.dialects.postgresql import dialect as postgres_dialect
    from trino.sqlalchemy.dialect import TrinoDialect

    dialects = {
        DatabaseServiceType.Postgres: postgres_dialect,
        DatabaseServiceType.Trino: TrinoDialect,
        DatabaseServiceType.Snowflake: snowflake_dialect,
    }
    table, metadata = _catalog_table(service_type, schema_name)
    orm = ometa_to_sqa_orm(table, metadata, sqlalchemy.MetaData())
    sql = str(sqlalchemy.select(orm.id).compile(dialect=dialects[service_type]()))
    sql_table = '"orders"' if service_type == DatabaseServiceType.Snowflake else "orders"
    assert f"FROM {expected_schema}.{sql_table}" in sql
    expected_quote = True if service_type == DatabaseServiceType.Snowflake and schema_name == "MixedCase" else None
    assert orm.__table__.schema.quote is expected_quote
    assert orm.__table__.schema == schema_name


@mark.parametrize("service_type", [DatabaseServiceType.Mssql, DatabaseServiceType.AzureSQL])
@mark.parametrize("table_type", ["Regular", "View"])
def test_production_tsql_sampler_qualifies_literal_schema(service_type, table_type):
    from sqlalchemy.dialects.mssql import dialect

    from metadata.generated.schema.entity.services.connections.database.azureSQLConnection import AzureSQLConnection
    from metadata.generated.schema.entity.services.connections.database.mssqlConnection import MssqlConnection
    from metadata.generated.schema.type.basic import ProfileSampleType
    from metadata.generated.schema.type.staticSamplingConfig import StaticSamplingConfig
    from metadata.sampler.sqlalchemy.azuresql.sampler import AzureSQLSampler
    from metadata.sampler.sqlalchemy.mssql.sampler import MssqlSampler

    entity, metadata = _catalog_table(service_type, "sales.archive", table_type)
    connection_type, sampler_type = (
        (MssqlConnection, MssqlSampler)
        if service_type == DatabaseServiceType.Mssql
        else (AzureSQLConnection, AzureSQLSampler)
    )
    engine = sqlalchemy.create_engine("sqlite://")
    try:
        with patch("metadata.sampler.sqlalchemy.sampler.get_ssl_connection", return_value=engine):
            sampler = sampler_type(
                service_connection_config=connection_type(
                    username="fixture", password="fixture", hostPort="localhost:1433", database="catalog"
                ),
                ometa_client=metadata,
                entity=entity,
            )
        static = StaticSamplingConfig(profileSample=100, profileSampleType=ProfileSampleType.PERCENTAGE)
        sql = str(sampler.get_sample_query(static).compile(dialect=dialect()))
        assert "FROM [sales.archive].orders" in sql
        assert ("TABLESAMPLE" in sql) == (table_type == "Regular")
        assert sampler.raw_dataset.__table__.schema == "sales.archive"
    finally:
        engine.dispose()


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
@mark.parametrize(
    "service_type, table_name",
    [
        (DatabaseServiceType.Doris, "doris_largeint_table"),
        (DatabaseServiceType.StarRocks, "starrocks_largeint_table"),
    ],
)
def test_largeint_columns_are_mapped_as_numeric(mock_schema, mock_database, service_type, table_name):
    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name=table_name,
        columns=[Column(name="big_id", dataType=DataType.LARGEINT, dataTypeDisplay="largeint")],
        serviceType=service_type,
    )

    orm_table = ometa_to_sqa_orm(table, None, sqlalchemy.MetaData())
    col = orm_table.__table__.columns["big_id"]

    assert not isinstance(col.type, CustomTypes.UNDETERMINED.value)
    assert isinstance(col.type, CustomTypes.LARGEINT.value)
    assert col.type.__class__.__name__ not in NOT_COMPUTE
    assert is_quantifiable(col.type)
    assert is_quantifiable(DataType.LARGEINT)
    reverse_map = CommonMapTypes.map_sqa_to_om_types()
    assert reverse_map[CustomTypes.LARGEINT.value] == {DataType.LARGEINT}
    assert DataType.LARGEINT not in reverse_map[sqlalchemy.NUMERIC]


@patch("metadata.profiler.orm.converter.base.get_orm_schema", return_value="schema")
@patch("metadata.profiler.orm.converter.base.get_orm_database", return_value="database")
def test_doris_largeint_numeric_metrics_and_sum_sql(mock_schema, mock_database):
    from metadata.ingestion.source.database.doris.connection import DorisPyMySQLDialect

    table = Table(
        id=UUID("1f8c1222-09a0-11ed-871b-ca4e864bb16a"),
        name="doris_largeint_metrics_table",
        columns=[
            Column(name="amount", dataType=DataType.LARGEINT, dataTypeDisplay="largeint"),
            Column(name="regular_int", dataType=DataType.INT, dataTypeDisplay="int"),
        ],
        serviceType=DatabaseServiceType.Doris,
    )

    orm_table = ometa_to_sqa_orm(table, None, sqlalchemy.MetaData())
    col = orm_table.__table__.columns["amount"]
    int_col = orm_table.__table__.columns["regular_int"]

    for metric_cls in (Mean, Sum, Min, Max, StdDev, FirstQuartile, Median, ThirdQuartile):
        expr = metric_cls(col).fn()
        assert expr is not None, f"{metric_cls.__name__} returned None for Doris LARGEINT column"

    doris_dialect = DorisPyMySQLDialect()
    # StarRocks uses the MySQL dialect and must also preserve the LARGEINT range.
    mysql_pymysql_dialect = MySQLDialect_pymysql()

    for dialect in (doris_dialect, mysql_pymysql_dialect):
        sum_sql = str(sqlalchemy.select(Sum(col).fn()).compile(dialect=dialect))
        assert "SUM(amount)" in sum_sql
        assert "CAST(" not in sum_sql

    mysql_int_sum_sql = str(sqlalchemy.select(Sum(int_col).fn()).compile(dialect=mysql_pymysql_dialect))
    assert "SUM(regular_int)" in mysql_int_sum_sql

    # Doris/StarRocks send 128-bit LARGEINT as MYSQL_TYPE_STRING while supports_native_decimal is True.
    max_int128 = "170141183460469231731687303715884105727"
    min_int128 = "-170141183460469231731687303715884105728"
    for dialect in (doris_dialect, mysql_pymysql_dialect):
        for sqa_type in (
            col.type,
            Min(col).fn().type,
            Max(col).fn().type,
            Sum(col).fn().type,
            FirstQuartile(col).fn().type,
            Median(col).fn().type,
            ThirdQuartile(col).fn().type,
        ):
            processor = sqa_type.result_processor(dialect, None)
            assert processor is not None
            assert processor(max_int128) == Decimal(max_int128)
            assert processor(min_int128) == Decimal(min_int128)
            assert processor(12.5) == 12.5
            assert processor(None) is None


@mark.parametrize(
    "column_type",
    [
        mysql.TINYINT(),
        mysql.SMALLINT(),
        mysql.INTEGER(),
        mysql.BIGINT(),
        mysql.BIGINT(unsigned=True),
        mysql.DECIMAL(10, 2),
    ],
    ids=["tinyint", "smallint", "int", "bigint", "unsigned-bigint", "decimal"],
)
def test_mysql_sum_preserves_numeric_values(column_type):
    col = sqlalchemy.Column("amount", column_type)
    sum_sql = str(sqlalchemy.select(Sum(col).fn()).compile(dialect=mysql.dialect()))

    assert "SUM(amount)" in sum_sql


def test_mysql_mapper_reads_year_and_bit_instead_of_undetermined():
    """MySQL YEAR and BIT had no entry in the common map, so their samples were stored
    as OPENMETADATA_UNDETERMIND[...]. The MySQL mapper uses the dialect's own types."""
    from metadata.profiler.orm.converter.mysql.converter import MySQLMapTypes, MySQLTime

    mapper = converter_registry[DatabaseServiceType.Mysql]()
    assert isinstance(mapper, MySQLMapTypes)
    for data_type, sqa_type in (
        (DataType.YEAR, mysql.YEAR),
        (DataType.BIT, mysql.BIT),
        (DataType.TIME, MySQLTime),
    ):
        assert mapper.return_custom_type(Column(name="c", dataType=data_type), DatabaseServiceType.Mysql) is sqa_type
        assert mapper.map_sqa_to_om_types()[sqa_type] == {data_type}
    # Other dialects keep the common map.
    assert MySQLMapTypes._TYPE_MAP is not CommonMapTypes._TYPE_MAP
    assert CommonMapTypes._TYPE_MAP[DataType.TIME] is sqlalchemy.TIME
    assert DataType.YEAR not in CommonMapTypes._TYPE_MAP
    assert DataType.BIT not in CommonMapTypes._TYPE_MAP


def test_mysql_time_reads_min_max_seconds_and_driver_timedeltas():
    """MIN/MAX of a MySQL TIME column compile to TIME_TO_SEC and return an int while the
    expression keeps the TIME type. SQLAlchemy's MySQL TIME reader failed on that int
    ('int' object has no attribute 'microseconds') and every static metric of the column was lost."""
    from datetime import time, timedelta

    from sqlalchemy.dialects.mysql import TIME

    from metadata.profiler.orm.converter.mysql.converter import MySQLTime

    dialect = MySQLDialect_pymysql()
    time_type = dialect.type_descriptor(MySQLTime())
    assert isinstance(time_type, MySQLTime)
    assert isinstance(time_type, TIME)  # MinFn/MaxFn still compile TIME_TO_SEC for it

    process = time_type.result_processor(dialect, None)
    assert process(45296) == 45296
    assert process(Decimal("45296.500")) == Decimal("45296.500")  # TIME(3)
    assert process(None) is None
    assert process(timedelta(hours=12, minutes=34, seconds=56)) == time(12, 34, 56)
    for duration in (timedelta(microseconds=-1), timedelta(hours=24), timedelta(hours=25)):
        assert process(duration) == duration

    column = sqlalchemy.Column("time_col", MySQLTime())
    for metric, sql in ((Min, "MIN(TIME_TO_SEC(time_col))"), (Max, "MAX(TIME_TO_SEC(time_col))")):
        assert sql in str(metric(column).fn().compile(dialect=dialect))


def test_custom_timestamp_is_scoped_to_mssql_and_azuresql():
    """CustomTimestamp decodes T-SQL rowversion bytes as int, so non-MSSQL dialects
    must keep sqlalchemy.TIMESTAMP (python_type == datetime) rather than inheriting it."""
    ts_col = Column(name="ts", dataType=DataType.TIMESTAMP)

    assert CommonMapTypes._TYPE_MAP[DataType.TIMESTAMP] is sqlalchemy.TIMESTAMP
    common_reverse_map = CommonMapTypes.map_sqa_to_om_types()
    assert common_reverse_map[sqlalchemy.TIMESTAMP] == {DataType.TIMESTAMP}
    assert CustomTypes.TIMESTAMP.value not in common_reverse_map

    for service_type in (
        DatabaseServiceType.Postgres,
        DatabaseServiceType.Mysql,
        DatabaseServiceType.Snowflake,
        DatabaseServiceType.BigQuery,
    ):
        orm_col = build_orm_col(0, ts_col, service_type)
        assert type(orm_col.type) is sqlalchemy.TIMESTAMP
        assert orm_col.type.python_type is datetime

    for service_type, mapper in (
        (DatabaseServiceType.Mssql, MssqlMapTypes),
        (DatabaseServiceType.AzureSQL, AzureSqlMapTypes),
    ):
        orm_col = build_orm_col(0, ts_col, service_type)
        assert type(orm_col.type) is CustomTypes.TIMESTAMP.value
        assert orm_col.type.python_type is int
        assert mapper.map_sqa_to_om_types()[CustomTypes.TIMESTAMP.value] == {DataType.TIMESTAMP}
