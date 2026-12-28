"""
Test the Informix connector: connection URL construction, SSL policy,
test-connection step coverage, source wiring, the scoped JDBC classpath, and the
catalogue lookup that restores Informix's large-object types.
"""

import json
import os
from collections import OrderedDict
from datetime import datetime, timedelta, timezone
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import MagicMock, patch

import pytest
from sqlalchemy import VARCHAR, Engine, MetaData, Table, cast, create_engine, literal, select
from sqlalchemy import Column as SAColumn
from sqlalchemy import column as sa_column
from sqlalchemy.engine.default import DefaultDialect
from sqlalchemy.engine.url import make_url
from sqlalchemy.exc import DBAPIError, OperationalError
from sqlalchemy.orm import sessionmaker
from sqlalchemy.pool import NullPool

from metadata.generated.schema.entity.data.storedProcedure import StoredProcedureType
from metadata.generated.schema.entity.data.table import Column, ColumnName, DataType, TableData
from metadata.generated.schema.entity.services.connections.database.informixConnection import (
    InformixConnection as InformixConnectionConfig,
)
from metadata.generated.schema.entity.services.serviceType import ServiceType
from metadata.generated.schema.security.ssl.verifySSLConfig import SslMode
from metadata.generated.schema.type.filterPattern import FilterPattern
from metadata.generated.schema.type.tableQuery import TableQuery
from metadata.ingestion.api.steps import InvalidSourceException
from metadata.ingestion.lineage.models import Dialect
from metadata.ingestion.lineage.parser import LineageParser
from metadata.ingestion.ometa.ometa_api import OpenMetadata
from metadata.ingestion.source.database.column_type_parser import ColumnTypeParser
from metadata.ingestion.source.database.informix.connection import (
    InformixConnection,
    _use_committed_read,
    get_connection_args,
    get_connection_url,
)
from metadata.ingestion.source.database.informix.dialect import (
    _SSL_CONTEXT_LOCK,
    INFORMIX_JDBC_JARS_ENV,
    TRUSTSTORE_PASSWORD,
    InformixDialect,
)
from metadata.ingestion.source.database.informix.lineage import InformixLineageSource
from metadata.ingestion.source.database.informix.metadata import (
    MAX_CACHED_SCHEMAS,
    InformixSource,
    InformixStoredProcedure,
    interval_display,
)
from metadata.ingestion.source.database.informix.queries import (
    INFORMIX_DRIVER_CONVERTIBLE_EXTENDED_TYPES,
    INFORMIX_GET_DRIVER_UNFRIENDLY_COLUMNS,
)
from metadata.ingestion.source.database.informix.usage import InformixUsageSource
from metadata.ingestion.source.database.lineage_source import LineageSource
from metadata.ingestion.source.database.sql_column_handler import SqlColumnHandlerMixin
from metadata.ingestion.source.database.usage_source import UsageSource
from metadata.profiler.interface.sqlalchemy.informix.profiler_interface import (
    InformixProfilerInterface,
)
from metadata.profiler.interface.sqlalchemy.profiler_interface import (
    SQAProfilerInterface,
)
from metadata.profiler.orm.functions.modulo import ModuloFn
from metadata.profiler.orm.functions.random_num import RandomNumFn
from metadata.profiler.orm.registry import is_blob
from metadata.profiler.processor.handle_partition import RANDOM_LABEL
from metadata.sampler.sqlalchemy.informix.sampler import InformixSampler, LVarchar
from metadata.sampler.sqlalchemy.sampler import SQASampler
from metadata.utils.service_spec.service_spec import BaseSpec

TEST_CONNECTION_JSON = (
    Path(__file__).parents[5]
    / "openmetadata-service/src/main/resources/json/data/testConnections/database/informix.json"
)

# Steps test_connection_db_common supplies from the generic inspector.
COMMON_STEPS = {"CheckAccess", "GetSchemas", "GetTables", "GetViews"}

# Informix coltype codes for the four large-object types.
COLTYPE_BYTE = 11
COLTYPE_TEXT = 12
COLTYPE_OPAQUE = 41

COLTYPE_CHAR = 0
COLTYPE_VARCHAR = 13
COLTYPE_LVARCHAR = 40

# Rows shaped like INFORMIX_GET_COLUMN_TYPES returns:
# (tabname, colname, basetype, collength, xtype).
LOB_ROWS = [
    ("t", "c_byte", COLTYPE_BYTE, 56, None),
    ("t", "c_text", COLTYPE_TEXT, 56, None),
    ("t", "c_clob", COLTYPE_OPAQUE, 72, "clob"),
    ("t", "c_blob", COLTYPE_OPAQUE, 72, "blob"),
]

# collength means two different things depending on the type: VARCHAR packs an
# optional reserved minimum into the high byte, CHAR and LVARCHAR do not and are
# the only ones that may exceed 255.
WIDTH_ROWS = [
    ("t", "a_char", COLTYPE_CHAR, 10, None),
    ("t", "b_char", COLTYPE_CHAR, 300, None),
    ("t", "c_vchar", COLTYPE_VARCHAR, 50, None),
    ("t", "d_vchar", COLTYPE_VARCHAR, 2610, None),
    ("t", "e_lvchar", COLTYPE_LVARCHAR, 1000, None),
]


def flattened(rows):
    """How the JDBC driver reports every one of them."""
    return [{"name": row[1], "type": VARCHAR(2147483647)} for row in rows]


def unsized(rows):
    """How the driver reports string columns: right type, no length at all."""
    return [{"name": row[1], "type": VARCHAR()} for row in rows]


def config(**overrides) -> InformixConnectionConfig:
    base = {
        "hostPort": "db.local:9088",
        "database": "spike",
        "username": "informix",
        "password": "in4mix",
        "serverName": "informix",
    }
    base.update(overrides)
    return InformixConnectionConfig(**base)


class TestConnectionUrl:
    def test_url_carries_informixserver(self):
        """serverName is required by the schema because the driver demands it."""
        assert get_connection_url(config(password="test-password")) == (
            "informix://informix:test-password@db.local:9088/spike?INFORMIXSERVER=informix&IFX_LOCK_MODE_WAIT=30"
        )

    def test_password_special_characters_are_escaped(self):
        """':' or '@' in a password silently truncates an unescaped URL."""
        assert "informix:p%40ss%3Aw%2Frd%3Fx@db.local" in get_connection_url(config(password="p@ss:w/rd?x"))

    @pytest.mark.parametrize("password", ["my password", "ünï cødé", "a+b"])
    def test_password_reaches_the_driver_unchanged(self, password):
        """SQLAlchemy decodes credentials with unquote, so quote_plus's '+' for a space survives as '+'."""
        assert make_url(get_connection_url(config(password=password))).password == password

    def test_connection_options_are_appended(self):
        assert "DELIMIDENT=y" in get_connection_url(config(connectionOptions={"DELIMIDENT": "y"}))

    @pytest.mark.parametrize(
        ("options", "expected"),
        [
            ({}, {"IFX_LOCK_MODE_WAIT": "30"}),
            ({"IFX_LOCK_MODE_WAIT": ""}, {"IFX_LOCK_MODE_WAIT": "30"}),
            ({"IFX_LOCK_MODE_WAIT": "10"}, {"IFX_LOCK_MODE_WAIT": "10"}),
            ({"ifx_lock_mode_wait": "0"}, {"ifx_lock_mode_wait": "0"}),
        ],
    )
    def test_jdbc_lock_wait_defaults_only_when_unspecified(self, options, expected):
        url = make_url(get_connection_url(config(connectionOptions=options)))
        assert url.query == {"INFORMIXSERVER": "informix", **expected}


CA_PEM = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----"
UNVERIFIED_MODES = [SslMode.require, SslMode.allow, SslMode.prefer]
VERIFY_MODES = [SslMode.verify_ca, SslMode.verify_full]


def url_params(connection: InformixConnectionConfig) -> dict[str, str]:
    with patch(
        "metadata.ingestion.source.database.informix.connection.build_truststore", return_value="/tmp/ca.jks"
    ) as build:
        query = make_url(get_connection_url(connection)).query
    return {**query, "_built_from": build.call_args.args[0] if build.called else None}


class TestSslPolicy:
    @pytest.mark.parametrize("mode", [None, SslMode.disable])
    def test_disable_and_unset_are_plaintext(self, mode):
        assert "SSLCONNECTION" not in url_params(config(sslMode=mode))
        assert "trust_server_certificate" not in get_connection_args(config(sslMode=mode))

    @pytest.mark.parametrize("mode", UNVERIFIED_MODES)
    def test_unverified_modes_encrypt_without_checking_the_certificate(self, mode):
        """The driver has no opportunistic negotiation, so allow/prefer encrypt like require."""
        params = url_params(config(sslMode=mode))
        assert params["SSLCONNECTION"] == "true"
        assert "SSL_TRUSTSTORE" not in params
        assert get_connection_args(config(sslMode=mode))["trust_server_certificate"] is True

    @pytest.mark.parametrize("mode", VERIFY_MODES)
    def test_verify_modes_check_against_the_given_ca(self, mode):
        params = url_params(config(sslMode=mode, sslConfig={"caCertificate": CA_PEM}))
        assert params["SSLCONNECTION"] == "true"
        assert params["SSL_TRUSTSTORE"] == "/tmp/ca.jks"
        assert params["SSL_TRUSTSTORE_PASSWORD"] == TRUSTSTORE_PASSWORD
        assert params["_built_from"] == CA_PEM
        assert "trust_server_certificate" not in get_connection_args(config(sslMode=mode))

    @pytest.mark.parametrize("mode", VERIFY_MODES)
    def test_verify_modes_without_a_ca_use_the_jvm_truststore(self, mode):
        """Never trust-any: a verifying mode must not quietly become an unverified channel."""
        params = url_params(config(sslMode=mode))
        assert params["SSLCONNECTION"] == "true"
        assert "SSL_TRUSTSTORE" not in params
        assert "trust_server_certificate" not in get_connection_args(config(sslMode=mode))

    def test_connection_arguments_are_kept_and_not_mutated(self):
        connection = config(sslMode=SslMode.require, connectionArguments={"IFX_LOCK_MODE_WAIT": "10"})
        assert get_connection_args(connection) == {"IFX_LOCK_MODE_WAIT": "10", "trust_server_certificate": True}
        assert connection.connectionArguments.root == {"IFX_LOCK_MODE_WAIT": "10"}


def test_connection_survives_refused_committed_read(caplog):
    cursor = MagicMock()
    cursor.execute.side_effect = RuntimeError("isolation setting refused")
    dbapi_connection = MagicMock()
    dbapi_connection.cursor.return_value = cursor
    engine = Engine(NullPool(lambda: dbapi_connection), DefaultDialect(), make_url("informix://"))
    _use_committed_read(engine)

    with caplog.at_level("WARNING"), engine.connect() as connection:
        assert connection.connection.dbapi_connection is dbapi_connection
        cursor.close.assert_called_once_with()

    assert any(
        "Could not set Committed Read" in message and "isolation setting refused" in message
        for message in caplog.messages
    )


class TestTestConnection:
    @pytest.mark.skipif(not TEST_CONNECTION_JSON.exists(), reason="service resources not on disk")
    def test_every_declared_step_is_covered(self):
        """
        Guards drift between informix.json and the code. A step declared in the
        JSON with nothing to run it reports as a failure in the UI.
        """
        declared = {s["name"] for s in json.loads(TEST_CONNECTION_JSON.read_text())["steps"]}

        with (
            patch("metadata.ingestion.source.database.informix.connection.test_connection_db_common") as common,
            patch.object(InformixConnection, "client", new=object()),
        ):
            InformixConnection(config()).test_connection(metadata=OpenMetadata.__new__(OpenMetadata))

        supplied = set(common.call_args.kwargs["queries"])
        assert declared == COMMON_STEPS | supplied, "informix.json steps and the steps the connector runs have diverged"


class TestServiceSpec:
    def test_service_spec_resolves(self):
        """
        BaseSpec resolves connectors purely by import path. A rename or a missing
        service_spec.py fails only at ingestion time, never at import time.
        """
        spec = BaseSpec.get_for_source(service_type=ServiceType.Database, source_type="informix")
        assert spec.metadata_source_class == "metadata.ingestion.source.database.informix.metadata.InformixSource"
        assert spec.connection_class == "metadata.ingestion.source.database.informix.connection.InformixConnection"
        assert (
            spec.profiler_class
            == "metadata.profiler.interface.sqlalchemy.informix.profiler_interface.InformixProfilerInterface"
        )
        assert spec.lineage_source_class == "metadata.ingestion.source.database.informix.lineage.InformixLineageSource"
        assert spec.usage_source_class == "metadata.ingestion.source.database.informix.usage.InformixUsageSource"

    def test_schema_declares_lineage_and_usage(self):
        """The UI offers a pipeline type only when the connection declares it."""
        declared = config()
        assert declared.supportsLineageExtraction
        assert declared.supportsUsageExtraction

    def test_rejects_foreign_connection_config(self):
        cockroach = {
            "type": "cockroach",
            "serviceName": "x",
            "serviceConnection": {
                "config": {
                    "type": "Cockroach",
                    "username": "u",
                    "authType": {"password": "p"},
                    "hostPort": "localhost:26257",
                    "database": "c",
                }
            },
            "sourceConfig": {"config": {"type": "DatabaseMetadata"}},
        }
        metadata = OpenMetadata.__new__(OpenMetadata)
        with pytest.raises(InvalidSourceException):
            InformixSource.create(cockroach, metadata)


class TestClasspath:
    def test_classpath_is_scoped_to_informix_jars(self):
        """
        Without an explicit ``jars`` list sqlalchemy-jdbcapi starts the JVM with
        every recommended driver -- ~190MB, and a 404 on the gbase coordinate.
        """
        with patch(
            "metadata.ingestion.source.database.informix.dialect.get_driver_path",
            side_effect=lambda name: Path(f"/cache/{name}.jar"),
        ) as get_path:
            _, kwargs = InformixDialect().create_connect_args(make_url("informix://u:p@h:9088/db?INFORMIXSERVER=srv"))

        assert [c.args[0] for c in get_path.call_args_list] == ["informix", "informix_bson"]
        assert kwargs["jars"] == ["/cache/informix.jar", "/cache/informix_bson.jar"]

    def test_jar_override_replaces_the_pinned_driver(self, monkeypatch):
        """A deployment shipping its own driver names it instead of the image's copy."""
        monkeypatch.setenv(INFORMIX_JDBC_JARS_ENV, os.pathsep.join(["/drivers/jdbc.jar", "/drivers/bson.jar", ""]))
        with patch("metadata.ingestion.source.database.informix.dialect.get_driver_path") as get_path:
            _, kwargs = InformixDialect().create_connect_args(make_url("informix://u:p@h:9088/db"))

        get_path.assert_not_called()
        assert kwargs["jars"] == ["/drivers/jdbc.jar", "/drivers/bson.jar"]


class TestTrustServerCertificate:
    """The flag travels as a connection argument and must not reach the driver."""

    @staticmethod
    def connect(**cparams):
        with (
            patch("metadata.ingestion.source.database.informix.dialect._trusting_any_server_certificate") as trusting,
            patch.object(DefaultDialect, "connect", return_value="conn") as base_connect,
        ):
            assert InformixDialect().connect(url="jdbc:x", **cparams) == "conn"
        return trusting, base_connect

    def test_the_handshake_trusts_any_certificate_when_asked(self):
        trusting, base_connect = self.connect(trust_server_certificate=True)
        trusting.assert_called_once()
        assert base_connect.call_args.kwargs == {"url": "jdbc:x"}

    def test_otherwise_the_jvm_default_context_is_left_alone(self):
        trusting, base_connect = self.connect()
        trusting.assert_not_called()
        assert base_connect.call_args.kwargs == {"url": "jdbc:x"}

    def test_a_verifying_handshake_waits_for_a_trusting_one(self):
        """A trusting connect swaps the JVM default; a verifying one inside that window would trust anything."""
        with patch.object(DefaultDialect, "connect", side_effect=lambda *_, **__: _SSL_CONTEXT_LOCK.locked()):
            assert InformixDialect().connect(url="jdbc:informix-sqli://h:1/db:SSLCONNECTION=true") is True
            assert InformixDialect().connect(url="jdbc:informix-sqli://h:1/db:INFORMIXSERVER=x") is False


ROUTINE_ROWS = [
    # (name, isproc, procid, paramtypes) as INFORMIX_GET_STORED_PROCEDURES returns them.
    ("add_two", "t", 300, "integer"),
    ("scale", "f", 301, "integer"),
    ("scale", "f", 302, "integer,integer"),
]


def list_routines(rows=ROUTINE_ROWS, **filter_pattern):
    source = InformixSource.__new__(InformixSource)
    source.source_config = SimpleNamespace(
        includeStoredProcedures=True,
        useFqnForFiltering=False,
        storedProcedureFilterPattern=FilterPattern(**filter_pattern) if filter_pattern else None,
    )
    source.context = MagicMock()
    engine = MagicMock()
    engine.connect.return_value.__enter__.return_value.execute.return_value.fetchall.return_value = rows
    source.engine = engine
    return {routine.name: routine for routine in source.get_stored_procedures()}


class TestStoredProcedures:
    def test_the_first_overload_keeps_the_bare_name(self):
        """The bare name is the FQN the routine had before it was overloaded, which
        its description, tags and owners hang off; only later overloads take a signature."""
        assert list(list_routines()) == ["add_two", "scale", "scale(integer,integer)"]
        assert list_routines()["scale"].proc_id == 301

    def test_routine_type_is_kept(self):
        routines = list_routines()
        assert not routines["add_two"].is_function
        assert routines["scale"].is_function

    @pytest.mark.parametrize(
        ("filter_pattern", "expected"),
        [
            ({"excludes": ["^scale$"]}, ["add_two"]),
            ({"excludes": [r"^scale\(integer\)$"]}, ["add_two", "scale(integer,integer)"]),
            ({"includes": ["^scale$"]}, ["scale", "scale(integer,integer)"]),
            ({"includes": [r"^scale\(integer,integer\)$"]}, ["scale(integer,integer)"]),
            ({"includes": ["^add_two$"]}, ["add_two"]),
        ],
    )
    def test_a_filter_names_the_routine_or_one_overload(self, filter_pattern, expected):
        """Excluding one overload leaves the others' names as they were."""
        assert list(list_routines(**filter_pattern)) == expected

    def test_request_carries_the_routine_type(self):
        source = InformixSource.__new__(InformixSource)
        source.context = MagicMock()
        source.metadata = MagicMock()
        with (
            patch.object(InformixSource, "_stored_procedure_code", return_value="RETURN a * 2"),
            patch.object(InformixSource, "register_record_stored_proc_request"),
            patch("metadata.ingestion.source.database.informix.metadata.fqn.build", return_value="svc.db.informix"),
        ):
            function, procedure = (
                next(iter(source.yield_stored_procedure(routine))).right
                for routine in (
                    InformixStoredProcedure(name="scale", proc_id=301, is_function=True),
                    InformixStoredProcedure(name="add_two", proc_id=300, is_function=False),
                )
            )
        assert function.storedProcedureType == StoredProcedureType.Function
        assert procedure.storedProcedureType == StoredProcedureType.StoredProcedure


def query_parser(source_class, **source_config):
    source = source_class.__new__(source_class)
    source.source_config = SimpleNamespace(resultLimit=1000, filterCondition=None, **source_config)
    return source


class TestQueryHistory:
    def test_statement_reads_syssqltrace_for_the_window(self):
        sql = query_parser(InformixUsageSource).get_sql_statement(
            datetime(2026, 11, 1, 0, 0, 0, 123456), datetime(2026, 11, 2)
        )
        assert "FROM sysmaster:syssqltrace" in sql
        assert "SELECT FIRST 1000" in sql
        assert """'/* {"app": "OpenMetadata", %} */%'""" in sql
        # A tick counter, not a time: it reads as a date in 1970.
        assert "sql_begintxtime" not in sql

    def test_window_is_compared_as_utc_epochs(self):
        """sql_finishtime is a UTC epoch; DBINFO('utc_to_datetime') would answer in the
        server's time zone and shift the window by its offset."""
        source = query_parser(InformixUsageSource)
        naive = source.get_sql_statement(datetime(2026, 11, 1), datetime(2026, 11, 2))
        aware = source.get_sql_statement(
            datetime(2026, 11, 1, 1, tzinfo=timezone(timedelta(hours=1))),
            datetime(2026, 11, 2, tzinfo=timezone.utc),
        )
        assert "sql_finishtime >= 1793491200" in naive
        assert "sql_finishtime < 1793577600" in naive
        assert aware == naive
        assert "utc_to_datetime" not in naive.lower()

    def test_filter_condition_is_appended(self):
        source = query_parser(InformixLineageSource)
        source.source_config.filterCondition = "sql_database = 'stores'"
        sql = source.get_sql_statement(datetime(2026, 11, 1), datetime(2026, 11, 2))
        assert "LIKE '%insert%into%select%'" in sql
        assert "AND (sql_database = 'stores')" in sql

    def test_usage_rewrites_the_database_qualifier(self):
        """database:owner.table is Informix-only; written database.owner.table the parser
        resolves it, database included."""
        source = query_parser(InformixUsageSource)
        with patch.object(UsageSource, "format_query", side_effect=lambda query: query):
            assert (
                source.format_query("SELECT * FROM stores:informix.customer JOIN informix.orders ON 1=1")
                == "SELECT * FROM stores.informix.customer JOIN informix.orders ON 1=1"
            )

    def test_lineage_rewrites_the_database_qualifier(self):
        source = query_parser(InformixLineageSource)
        traced = TableQuery(
            query="INSERT INTO stores:informix.target SELECT * FROM other:informix.source", serviceName="svc"
        )
        with patch.object(LineageSource, "yield_table_query", return_value=iter([traced])):
            (table_query,) = source.yield_table_query()
        parser = LineageParser(table_query.query, Dialect.ANSI)
        assert [str(table) for table in parser.source_tables] == ["other.informix.source"]
        assert [str(table) for table in parser.target_tables] == ["stores.informix.target"]

    def test_sources_reject_foreign_connection_config(self):
        cockroach = {
            "type": "cockroach-usage",
            "serviceName": "x",
            "serviceConnection": {
                "config": {
                    "type": "Cockroach",
                    "username": "u",
                    "authType": {"password": "p"},
                    "hostPort": "localhost:26257",
                    "database": "c",
                }
            },
            "sourceConfig": {"config": {"type": "DatabaseUsage"}},
        }
        with pytest.raises(InvalidSourceException):
            InformixUsageSource.create(cockroach, OpenMetadata.__new__(OpenMetadata))


def build_source(rows):
    """An InformixSource whose catalogue lookup returns ``rows``."""
    source = InformixSource.__new__(InformixSource)
    source._column_overrides_cache = OrderedDict()
    connection = MagicMock()
    connection.execute.return_value.fetchall.return_value = rows
    return source, connection


def correct_columns(rows, columns, table="t", schema="informix"):
    source, connection = build_source(rows)
    with (
        patch.object(InformixSource, "connection", property(lambda self: connection)),
        patch.object(SqlColumnHandlerMixin, "_get_columns_internal", return_value=columns),
    ):
        return source._get_columns_internal(schema, table, "db", MagicMock())


class TestLargeObjectTypes:
    """
    Informix reports BYTE, TEXT, CLOB and BLOB to JDBC all as
    VARCHAR(2147483647). These guard the catalogue lookup that restores them.
    """

    def test_each_large_type_is_restored(self):
        corrected = correct_columns(LOB_ROWS, flattened(LOB_ROWS))
        resolved = {
            column["name"]: (ColumnTypeParser.get_column_type(column["type"]), column["system_data_type"])
            for column in corrected
        }
        assert resolved == {
            "c_byte": ("BYTES", "BYTE"),
            "c_text": ("TEXT", "TEXT"),
            "c_clob": ("CLOB", "CLOB"),
            "c_blob": ("BLOB", "BLOB"),
        }

    def test_every_restored_type_is_skipped_by_the_profiler(self):
        """The point of restoring the type: is_blob() must then recognise it."""
        for column in correct_columns(LOB_ROWS, flattened(LOB_ROWS)):
            om_type = DataType(ColumnTypeParser.get_column_type(column["type"]))
            assert is_blob(om_type), f"{column['name']} resolved to {om_type}, which is not skipped"

    def test_boolean_is_not_treated_as_a_large_object(self):
        """
        BOOLEAN shares coltype 41 with the smart large objects. Matching on 41
        alone would make every boolean column unprofilable.
        """
        corrected = correct_columns(
            [("t", "c_bool", COLTYPE_OPAQUE, 1, "boolean")], [{"name": "c_bool", "type": VARCHAR()}]
        )
        assert "system_data_type" not in corrected[0]
        assert ColumnTypeParser.get_column_type(corrected[0]["type"]) == "VARCHAR"

    def test_not_null_columns_are_still_recognised(self):
        """coltype carries flags above the low byte: BYTE NOT NULL arrives as 267."""
        corrected = correct_columns(
            [("t", "c_byte", 267 % 256, 56, None)], [{"name": "c_byte", "type": VARCHAR(2147483647)}]
        )
        assert corrected[0]["system_data_type"] == "BYTE"

    def test_unrelated_columns_are_untouched(self):
        corrected = correct_columns(
            [("t", "c_byte", COLTYPE_BYTE, 56, None)],
            [{"name": "age", "type": VARCHAR()}, {"name": "c_byte", "type": VARCHAR(2147483647)}],
        )
        assert "system_data_type" not in corrected[0]
        assert corrected[1]["system_data_type"] == "BYTE"

    def test_declared_width_is_restored(self):
        """The driver reports no length for string columns, and OM then reads 1."""
        corrected = correct_columns(WIDTH_ROWS, unsized(WIDTH_ROWS))
        assert {c["name"]: c["type"].length for c in corrected} == {
            "a_char": 10,
            "b_char": 300,
            "c_vchar": 50,
            "d_vchar": 50,
            "e_lvchar": 1000,
        }

    def test_the_two_collength_encodings_are_told_apart(self):
        """Masking the wrong type corrupts silently rather than failing.

        VARCHAR(50,10) stores 50 + 10*256 and needs masking; CHAR(300) stores 300
        and must not be masked, or it becomes a plausible-looking 44.
        """
        rows = [("t", "wide", COLTYPE_CHAR, 300, None), ("t", "reserved", COLTYPE_VARCHAR, 2610, None)]
        widths = {c["name"]: c["type"].length for c in correct_columns(rows, unsized(rows))}
        assert widths == {"wide": 300, "reserved": 50}

    def test_large_objects_are_not_given_a_width(self):
        """Their collength describes the descriptor, not the data."""
        corrected = correct_columns(LOB_ROWS, flattened(LOB_ROWS))
        assert all(getattr(c["type"], "length", None) != 56 for c in corrected)

    def test_catalogue_failure_degrades_instead_of_raising(self):
        """Reflection still works without the lookup; the types are just coarser."""
        source = InformixSource.__new__(InformixSource)
        source._column_overrides_cache = OrderedDict()
        connection = MagicMock()
        connection.execute.side_effect = RuntimeError("no privilege on syscolumns")
        columns = [{"name": "age", "type": VARCHAR()}]

        with (
            patch.object(InformixSource, "connection", property(lambda self: connection)),
            patch.object(SqlColumnHandlerMixin, "_get_columns_internal", return_value=columns),
        ):
            assert source._get_columns_internal("informix", "t", "db", MagicMock()) == columns

    def test_schema_cache_is_bounded(self):
        source, connection = build_source([])
        with patch.object(InformixSource, "connection", property(lambda self: connection)):
            for index in range(MAX_CACHED_SCHEMAS + 25):
                source._column_overrides("db", f"schema_{index}")

        assert len(source._column_overrides_cache) == MAX_CACHED_SCHEMAS
        assert ("db", "schema_0") not in source._column_overrides_cache

    def test_schema_is_looked_up_once(self):
        source, connection = build_source([])
        with patch.object(InformixSource, "connection", property(lambda self: connection)):
            for _ in range(5):
                source._column_overrides("db", "informix")

        assert connection.execute.call_count == 1

    def test_each_database_is_looked_up_separately(self):
        """Almost every Informix database owns its tables as "informix".

        Keying the cache on the schema name alone answers every database with
        the first one's columns, so a CLOB in the second database keeps the
        VARCHAR(2147483647) the driver reported and the profiler then tries to
        GROUP BY it.
        """
        source, connection = build_source([])
        with patch.object(InformixSource, "connection", property(lambda self: connection)):
            source._column_overrides("first_db", "informix")
            source._column_overrides("second_db", "informix")

        assert connection.execute.call_count == 2


def build_interface(om_columns):
    interface = InformixProfilerInterface.__new__(InformixProfilerInterface)
    interface.table_entity = SimpleNamespace(
        name=ColumnName(root="t"),
        columns=[Column(name=ColumnName(root=name), dataType=data_type) for name, data_type in om_columns],
    )
    return interface


class TestIntervalDisplay:
    # syscolumns.collength as Informix stores it for each declaration.
    @pytest.mark.parametrize(
        ("collength", "expected"),
        [
            (1128, "INTERVAL HOUR TO MINUTE"),
            (1538, "INTERVAL YEAR TO MONTH"),
            (2378, "INTERVAL DAY TO SECOND"),
            (1933, "INTERVAL MINUTE TO FRACTION(3)"),
        ],
    )
    def test_qualifier_is_decoded(self, collength, expected):
        assert interval_display(collength) == expected


class TestProfilerInterface:
    def test_large_object_columns_are_skipped(self):
        interface = build_interface(
            [
                ("age", DataType.INT),
                ("c_byte", DataType.BYTES),
                ("c_text", DataType.TEXT),
                ("c_clob", DataType.CLOB),
                ("c_blob", DataType.BLOB),
                ("nm", DataType.VARCHAR),
            ]
        )
        orm = [SimpleNamespace(name=n) for n in ("age", "c_byte", "c_text", "c_clob", "c_blob", "nm")]

        with patch.object(SQAProfilerInterface, "get_columns", return_value=orm):
            assert [c.name for c in interface.get_columns()] == ["age", "nm"]

    def test_tables_without_large_objects_are_unchanged(self):
        interface = build_interface([("age", DataType.INT), ("nm", DataType.VARCHAR)])
        orm = [SimpleNamespace(name="age"), SimpleNamespace(name="nm")]

        with patch.object(SQAProfilerInterface, "get_columns", return_value=orm):
            assert interface.get_columns() == orm

    def test_rejected_query_drops_one_column_not_the_run(self):
        """The backstop for an Informix type the type-based skip doesn't know."""
        interface = InformixProfilerInterface.__new__(InformixProfilerInterface)
        runner = MagicMock(table_name="t")
        runner.select_first_from_sample.side_effect = DBAPIError(
            None, None, RuntimeError("Blobs are not allowed in this expression")
        )
        assert interface._compute_static_metrics([], runner, SimpleNamespace(name="odd"), None) is None

    @pytest.mark.parametrize(
        "error",
        [
            OperationalError(None, None, ConnectionError("connection lost"), connection_invalidated=True),
            DBAPIError(None, None, ConnectionError("connection reset")),
        ],
    )
    def test_connection_failure_reaches_worker(self, error):
        interface = InformixProfilerInterface.__new__(InformixProfilerInterface)
        runner = MagicMock(table_name="t")
        runner.select_first_from_sample.side_effect = error

        with pytest.raises(DBAPIError) as raised:
            interface._compute_static_metrics([], runner, SimpleNamespace(name="odd"), None)
        assert raised.value is error


def build_sampler(unfriendly, *, raises=False, sample_query=None):
    """A sampler whose catalogue lookup returns (column, castable) pairs."""
    sampler = InformixSampler.__new__(InformixSampler)
    sampler._table = SimpleNamespace(__table__=SimpleNamespace(name="t", schema="informix"))
    sampler._driver_unfriendly = None
    sampler.sample_query = sample_query

    connection = MagicMock()
    if raises:
        connection.connect.side_effect = RuntimeError("catalogue unreachable")
    else:
        conn = connection.connect.return_value.__enter__.return_value
        conn.execute.return_value.fetchall.return_value = [(name, int(ok)) for name, ok in unfriendly]
    sampler.connection = connection
    return sampler


class TestSampler:
    def test_columns_that_cannot_be_cast_are_left_out(self):
        sampler = build_sampler([("d_opaque", False), ("d_row", False), ("d_set", False)])
        orm = [SimpleNamespace(name=n) for n in ("id", "d_opaque", "d_distinct", "d_row", "d_set", "d_plain")]

        with patch.object(SQASampler, "get_columns", return_value=orm):
            assert [c.name for c in sampler.get_columns()] == ["id", "d_distinct", "d_plain"]

    def test_castable_columns_are_kept(self):
        """A cast recovers the data, so the column must survive the column list.

        Dropping it would be the easy fix and would lose exactly the columns
        that tend to matter most.
        """
        sampler = build_sampler([("d_tagged", True), ("d_opaque", False)])
        orm = [SimpleNamespace(name=n) for n in ("id", "d_tagged", "d_opaque")]

        with patch.object(SQASampler, "get_columns", return_value=orm):
            assert [c.name for c in sampler.get_columns()] == ["id", "d_tagged"]

    def test_tables_without_them_are_unchanged(self):
        sampler = build_sampler([])
        orm = [SimpleNamespace(name="id"), SimpleNamespace(name="nm")]

        with patch.object(SQASampler, "get_columns", return_value=orm):
            assert sampler.get_columns() == orm

    def test_unreadable_catalogue_still_samples(self):
        """Degrade to the old behaviour rather than losing the table entirely.

        Most tables have no such column, so attempting the sample is better than
        refusing to sample because the type lookup failed.
        """
        sampler = build_sampler([], raises=True)
        orm = [SimpleNamespace(name="id")]

        with patch.object(SQASampler, "get_columns", return_value=orm):
            assert sampler.get_columns() == orm

    def test_the_catalogue_is_read_once_per_table(self):
        sampler = build_sampler([("d_opaque", False)])
        orm = [SimpleNamespace(name="id")]

        with patch.object(SQASampler, "get_columns", return_value=orm):
            for _ in range(5):
                sampler.get_columns()

        assert sampler.connection.connect.call_count == 1

    def test_tables_needing_no_cast_use_the_base_implementation(self):
        """The override only earns its keep on the rare table that needs it."""
        sampler = build_sampler([("d_opaque", False)])

        with patch.object(SQASampler, "fetch_sample_data", return_value="base") as base:
            assert sampler.fetch_sample_data(None) == "base"
        base.assert_called_once()

    def test_an_empty_selection_samples_nothing(self):
        """The base method reads [] as "every column", including the ones get_columns() dropped."""
        sampler = build_sampler([("d_opaque", False)])

        with patch.object(SQASampler, "fetch_sample_data") as base:
            assert sampler.fetch_sample_data([]) == TableData(columns=[], rows=[])
        base.assert_not_called()

    def test_user_sample_query_wins_over_the_cast_path(self):
        """A custom sample query often exists to filter sensitive rows out, so a
        castable column must not route around it and sample the whole table."""
        sampler = build_sampler([("d_tagged", True)], sample_query="SELECT * FROM t WHERE public = 't'")

        with patch.object(SQASampler, "_fetch_sample_data_from_user_query", return_value="user") as user_query:
            assert sampler.fetch_sample_data(None) == "user"
        user_query.assert_called_once()
        sampler.connection.connect.assert_not_called()

    @pytest.mark.parametrize("requested", [None, ["random", "opaque"]])
    def test_cast_sample_preserves_physical_random_columns(self, requested):
        engine = create_engine("sqlite://")
        table = Table("sample", MetaData(), SAColumn("random", VARCHAR), SAColumn("opaque", VARCHAR))
        table.create(engine)
        with engine.begin() as conn:
            conn.execute(table.insert(), {"random": "physical", "opaque": "recovered"})

        sampler = build_sampler([("opaque", True)])
        sampler._table = table
        sampler._driver_unfriendly = {"opaque": True}
        sampler.session_factory = sessionmaker(bind=engine)
        sampler.sample_limit = 10
        sampled = select(table, literal(42).label("random_")).cte("sampled")
        columns = None if requested is None else [table.c[name] for name in requested]
        with patch.object(sampler, "get_dataset", return_value=sampled):
            result = sampler.fetch_sample_data(columns)

        assert [column.root for column in result.columns] == ["random", "opaque"]
        assert result.rows == [["physical", "recovered"]]
        engine.dispose()

    def test_cast_renders_as_lvarchar(self):
        """The cast has to name a type Informix accepts, or every sample fails."""
        compiled = str(select(cast(sa_column("body"), LVarchar()).label("body")).compile(dialect=InformixDialect()))
        assert "CAST(body AS LVARCHAR)" in compiled

    def test_boolean_stays_sampleable(self):
        """BOOLEAN is an extended type on coltype 41, like the opaque types.

        Dropping it from the convertible list would silently stop sampling every
        boolean column on the server -- the same trap c_bool guards in the
        profiler tests.
        """
        assert set(INFORMIX_DRIVER_CONVERTIBLE_EXTENDED_TYPES) == {"lvarchar", "boolean", "blob", "clob"}

    def test_distinct_types_are_judged_by_their_source(self):
        """A distinct type behaves as whatever it was built from.

        Over LVARCHAR the driver returns it; over an opaque type it fails just
        like the opaque type does. Its own name and mode say neither.
        """
        assert "b.extended_id = x.source" in INFORMIX_GET_DRIVER_UNFRIENDLY_COLUMNS
        assert "NVL(b.name, x.name)" in INFORMIX_GET_DRIVER_UNFRIENDLY_COLUMNS

    def test_sampling_does_not_call_a_random_function(self):
        """Informix has no RANDOM(), RAND(), or per-row DBINFO value.

        The default compilation emits ABS(RANDOM()) * 100, which Informix
        rejects with "674: Routine (random) can not be resolved" -- and that
        kills every profiler metric that samples. rowid is not a way out: it
        raises "857: Rowids do not exist on table" on fragmented tables.
        """
        compiled = str(select(ModuloFn(RandomNumFn(), 100).label(RANDOM_LABEL)).compile(dialect=InformixDialect()))
        # The label is called "random"; what must not appear is a call to it.
        assert "RANDOM(" not in compiled.upper()
        assert "MOD(0," in compiled

    def test_castability_comes_from_syscasts(self):
        """Whether a column can be recovered is the server's answer, not a guess."""
        assert "syscasts" in INFORMIX_GET_DRIVER_UNFRIENDLY_COLUMNS
        assert "'lvarchar'" in INFORMIX_GET_DRIVER_UNFRIENDLY_COLUMNS
