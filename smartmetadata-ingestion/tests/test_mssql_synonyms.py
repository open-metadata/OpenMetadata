# Copyright 2026 SmartMetadata authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0

from __future__ import annotations

import pytest

from smartmetadata_ingestion.config import SourceConfig
from smartmetadata_ingestion.connectors.mssql import MssqlSource
from smartmetadata_ingestion.connectors.mssql_common import (
    ColumnRow,
    DatabaseRow,
    SchemaRow,
    SequenceCatalogReader,
    TableRow,
)
from smartmetadata_ingestion.connectors.mssql_synonyms import (
    SynonymMap,
    SynonymRow,
    SynonymUnresolvedReason,
    build_synonym_map,
    parse_base_object_name,
    split_sql_server_identifier,
)
from smartmetadata_ingestion.records import TableRecord
from smartmetadata_ingestion.sinks.metadata_rest import _table_payload


def _fqn(database: str, schema: str, table: str) -> str:
    return f"sqlserver.{database}.{schema}.{table}"


# -- identifier parsing -------------------------------------------------------


@pytest.mark.parametrize(
    "raw,parts",
    [
        ("dbo.Orders", ["dbo", "Orders"]),
        ("Orders", ["Orders"]),
        ("[my.db].[dbo].[order.items]", ["my.db", "dbo", "order.items"]),
        ("[a]]b].dbo.t", ["a]b", "dbo", "t"]),
        ("[dbo].[Orders]", ["dbo", "Orders"]),
        ("AdventureWorks.Sales.Orders", ["AdventureWorks", "Sales", "Orders"]),
    ],
)
def test_split_sql_server_identifier(raw, parts) -> None:
    assert split_sql_server_identifier(raw) == parts


@pytest.mark.parametrize(
    "base_object,database,target,reason",
    [
        ("AdventureWorks.Sales.Orders", "OtherDb", ("AdventureWorks", "Sales", "Orders"), None),
        ("Sales.Orders", "AdventureWorks", ("AdventureWorks", "Sales", "Orders"), None),
        ("Orders", "AdventureWorks", ("AdventureWorks", "dbo", "Orders"), None),
        (".Sales.Orders", "AdventureWorks", ("AdventureWorks", "Sales", "Orders"), None),
        ("[my.db].[dbo].[order.items]", "AdventureWorks", ("my.db", "dbo", "order.items"), None),
        (
            "server.AdventureWorks.Sales.Orders",
            "AdventureWorks",
            None,
            SynonymUnresolvedReason.REMOTE_TARGET_UNMAPPED,
        ),
        ("", "AdventureWorks", None, SynonymUnresolvedReason.UNRESOLVED),
        ("   ", "AdventureWorks", None, SynonymUnresolvedReason.UNRESOLVED),
        ("a.b.c.d.e", "AdventureWorks", None, SynonymUnresolvedReason.UNRESOLVED),
        ("Sales.", "AdventureWorks", None, SynonymUnresolvedReason.UNRESOLVED),
    ],
)
def test_parse_base_object_name(base_object, database, target, reason) -> None:
    parsed, parsed_reason = parse_base_object_name(base_object, database)
    if target is None:
        assert parsed is None
        assert parsed_reason is reason
    else:
        assert parsed is not None
        assert (parsed.database, parsed.schema_name, parsed.table) == target
        assert parsed_reason is None


# -- SynonymMap -----------------------------------------------------------------


def test_synonym_map_aliases_sorted_and_consumed() -> None:
    synonym_map = SynonymMap()
    assert synonym_map.is_empty()
    assert synonym_map.add("svc.db.dbo.Orders", "svc.db.Sales.OrdersAlias") is True
    assert synonym_map.add("svc.db.dbo.Orders", "svc.db.dbo.Alias2") is True
    assert not synonym_map.is_empty()
    # Case-insensitive lookup, case-preserving values, sorted.
    assert synonym_map.aliases_for("SVC.DB.DBO.ORDERS") == [
        "svc.db.Sales.OrdersAlias",
        "svc.db.dbo.Alias2",
    ]
    assert synonym_map.aliases_for("svc.db.dbo.Orders") == [
        "svc.db.Sales.OrdersAlias",
        "svc.db.dbo.Alias2",
    ]
    # Consumed targets no longer report as unresolved.
    assert synonym_map.unresolved() == []
    assert synonym_map.aliases_for("svc.db.dbo.Missing") is None


def test_synonym_map_cap_and_unresolved() -> None:
    synonym_map = SynonymMap(max_entries=2)
    assert synonym_map.add("svc.db.dbo.A", "svc.db.dbo.A1") is True
    assert synonym_map.add("svc.db.dbo.B", "svc.db.dbo.B1") is True
    assert synonym_map.add("svc.db.dbo.C", "svc.db.dbo.C1") is False
    synonym_map.record_unresolved("svc.db.dbo.D1", SynonymUnresolvedReason.UNRESOLVED)
    unresolved = synonym_map.unresolved()
    assert ("svc.db.dbo.D1", "Unresolved") in unresolved
    # Never-consumed targets report as unresolved too.
    assert ("svc.db.dbo.A1", "Unresolved") in unresolved
    assert ("svc.db.dbo.B1", "Unresolved") in unresolved


# -- build_synonym_map ------------------------------------------------------------


def test_build_synonym_map_across_databases() -> None:
    def list_synonyms(database: str) -> list[SynonymRow]:
        if database == "AdventureWorks":
            return [
                SynonymRow("Sales", "OrdersAlias", "AdventureWorks.Sales.Orders"),
                SynonymRow("Sales", "RemoteAlias", "server.OtherDb.dbo.T"),
                SynonymRow("dbo", "BareAlias", "Orders"),
            ]
        if database == "OtherDb":
            return [SynonymRow("dbo", "CrossAlias", "AdventureWorks.Sales.Orders")]
        raise RuntimeError("offline")

    synonym_map = build_synonym_map(list_synonyms, ["AdventureWorks", "OtherDb", "Gone"], _fqn)
    assert synonym_map.aliases_for("sqlserver.AdventureWorks.Sales.Orders") == [
        "sqlserver.AdventureWorks.Sales.OrdersAlias",
        "sqlserver.OtherDb.dbo.CrossAlias",
    ]
    unresolved = synonym_map.unresolved()
    assert ("sqlserver.AdventureWorks.Sales.RemoteAlias", "RemoteTargetUnmapped") in unresolved
    assert ("sqlserver.AdventureWorks.dbo.BareAlias", "Unresolved") in unresolved
    # The bare name resolves against its own database with the dbo default.
    assert synonym_map.aliases_for("sqlserver.AdventureWorks.dbo.Orders") == [
        "sqlserver.AdventureWorks.dbo.BareAlias",
    ]
    # Consuming the bare target drops it from the unresolved list; the
    # explicitly unresolvable synonym stays, and the database that could
    # not be read ("Gone") was skipped, not fatal.
    assert synonym_map.unresolved() == [
        ("sqlserver.AdventureWorks.Sales.RemoteAlias", "RemoteTargetUnmapped")
    ]


# -- MssqlSource integration -------------------------------------------------------


def _source(*, include_synonyms: bool, synonyms: list[SynonymRow] | None = None) -> MssqlSource:
    connection = {
        "hostPort": "localhost:1433",
        "username": "sa",
        "password": "Secret123!",
        "database": "AdventureWorks",
        "scheme": "mssql+pytds",
        "includeSynonyms": include_synonyms,
    }
    reader = SequenceCatalogReader(
        databases=[DatabaseRow("AdventureWorks")],
        schemas=[SchemaRow("AdventureWorks", "Sales")],
        tables=[TableRow("AdventureWorks", "Sales", "Orders", "BASE TABLE")],
        columns=[
            ColumnRow("AdventureWorks", "Sales", "Orders", "Id", "int", 1),
        ],
        synonyms=synonyms or [],
    )
    return MssqlSource(
        SourceConfig(
            type="mssql",
            service_name="sqlserver",
            connection=connection,
            include_databases=["AdventureWorks"],
            include_schemas=["Sales"],
            store_connection_secrets=True,
        ),
        reader=reader,
    )


def test_mssql_synonyms_attached_to_table_record() -> None:
    source = _source(
        include_synonyms=True,
        synonyms=[
            SynonymRow(
                "Sales",
                "OrdersAlias",
                "AdventureWorks.Sales.Orders",
                database_name="AdventureWorks",
            ),
            SynonymRow(
                "Sales",
                "NowhereAlias",
                "AdventureWorks.Sales.Missing",
                database_name="AdventureWorks",
            ),
        ],
    )
    source.prepare()
    records = list(source.produce())
    tables = [r for r in records if isinstance(r, TableRecord)]
    assert len(tables) == 1
    assert tables[0].aliases == ["sqlserver.AdventureWorks.Sales.OrdersAlias"]
    # The alias reaches the create payload the sink sends.
    assert _table_payload(tables[0])["aliases"] == [
        "sqlserver.AdventureWorks.Sales.OrdersAlias"
    ]
    # The unresolvable synonym is reported at close, not fatal.
    source.close()


def test_mssql_synonyms_disabled_skips_discovery() -> None:
    source = _source(
        include_synonyms=False,
        synonyms=[
            SynonymRow(
                "Sales",
                "OrdersAlias",
                "AdventureWorks.Sales.Orders",
                database_name="AdventureWorks",
            ),
        ],
    )
    source.prepare()
    assert source.get_table_aliases("Orders", "Sales", "AdventureWorks") is None
    records = list(source.produce())
    tables = [r for r in records if isinstance(r, TableRecord)]
    assert tables[0].aliases == []
    assert "aliases" not in _table_payload(tables[0])


def test_mssql_synonym_sweep_failure_does_not_abort_run() -> None:
    class _FailingReader(SequenceCatalogReader):
        def list_synonyms(self, database: str) -> list[SynonymRow]:
            raise RuntimeError("no VIEW DEFINITION grant")

    connection = {
        "hostPort": "localhost:1433",
        "username": "sa",
        "password": "Secret123!",
        "database": "AdventureWorks",
        "scheme": "mssql+pytds",
        "includeSynonyms": True,
    }
    source = MssqlSource(
        SourceConfig(
            type="mssql",
            service_name="sqlserver",
            connection=connection,
        ),
        reader=_FailingReader(
            databases=[DatabaseRow("AdventureWorks")],
            schemas=[SchemaRow("AdventureWorks", "Sales")],
            tables=[TableRow("AdventureWorks", "Sales", "Orders", "BASE TABLE")],
            columns=[ColumnRow("AdventureWorks", "Sales", "Orders", "Id", "int", 1)],
        ),
    )
    source.prepare()  # must not raise
    assert source.get_table_aliases("Orders", "Sales", "AdventureWorks") is None
    records = list(source.produce())
    assert any(isinstance(r, TableRecord) for r in records)
