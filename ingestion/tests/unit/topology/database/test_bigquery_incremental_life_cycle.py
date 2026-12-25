#  Copyright 2026 Collate
#  Licensed under the Collate Community License, Version 1.0 (the "License");
#  you may not use this file except in compliance with the License.
#  You may obtain a copy of the License at
#  https://github.com/open-metadata/OpenMetadata/blob/main/ingestion/LICENSE
#  Unless required by applicable law or agreed to in writing, software
#  distributed under the License is distributed on an "AS IS" BASIS,
#  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
#  See the License for the specific language governing permissions and
#  limitations under the License.
"""An incremental run refreshes `lifeCycle.updated` of the tables it does not extract."""

import threading
from datetime import datetime, timezone
from types import SimpleNamespace
from uuid import uuid4

import pytest
from google.api_core.exceptions import Forbidden
from google.cloud.bigquery import Table as BigQueryTable

from metadata.generated.schema.api.data.createTable import CreateTableRequest
from metadata.generated.schema.entity.data.table import Table, TableType
from metadata.generated.schema.entity.services.connections.database.bigQueryConnection import BigQueryConnection
from metadata.generated.schema.metadataIngestion.databaseServiceMetadataPipeline import DatabaseServiceMetadataPipeline
from metadata.ingestion.api.status import Status
from metadata.ingestion.models.life_cycle import OMetaLifeCycleData
from metadata.ingestion.models.topology import TopologyContextManager
from metadata.ingestion.source.database.bigquery.incremental_table_processor import BigQueryIncrementalTableProcessor
from metadata.ingestion.source.database.bigquery.metadata import BigquerySource
from metadata.ingestion.source.database.bigquery.sharding import inventory_families
from metadata.utils.lru_cache import LRUCache

SCHEMA_FQN = "demo_service.demo_project.demo_dataset"
CREATED = 1767225600000
STORED = 1767312000000
WRITTEN = 1767398400123
ACCESSED = 1767400000000


def catalog_table(name, updated=STORED, table_type=TableType.Regular):
    return Table(
        id=uuid4(),
        name=name,
        fullyQualifiedName=f"{SCHEMA_FQN}.{name}",
        columns=[],
        tableType=table_type,
        lifeCycle={
            "created": {"timestamp": CREATED},
            "updated": {"timestamp": updated},
            "accessed": {"timestamp": ACCESSED, "accessedByAProcess": "dashboard"},
        },
    )


class Catalog:
    """The OpenMetadata client boundary."""

    def __init__(self, tables):
        self.tables = {table.fullyQualifiedName.root: table for table in tables}
        self.life_cycle_error = None

    def list_all_entities(self, entity, fields=None, params=None):
        assert entity is Table
        assert params["databaseSchema"] == SCHEMA_FQN
        if params.get("tableRegex"):
            yield from (table for table in self.tables.values() if table.tableSharding)
            return
        assert "lifeCycle" in fields
        if self.life_cycle_error:
            raise self.life_cycle_error
        yield from self.tables.values()

    def get_by_name(self, entity, fqn, include=None):
        return self.tables.get(fqn)


class Warehouse:
    """The BigQuery client boundary: `modified` maps each live table to its last modified time."""

    def __init__(self, modified):
        self.modified = modified
        self.extracted = []
        self.queries = []
        self.query_error = None

    def list_tables(self, dataset):
        return [SimpleNamespace(table_id=name, table_type="TABLE") for name in self.modified]

    def get_table(self, name):
        table_name = name.rsplit(".", 1)[-1]
        self.extracted.append(table_name)
        table = BigQueryTable(name)
        table._properties["creationTime"] = str(CREATED)
        table._properties["lastModifiedTime"] = str(self.modified[table_name])
        return table

    def get_dataset(self, name):
        return SimpleNamespace(location="EU")

    def query(self, query, location=None):
        self.queries.append((query, location))
        if self.query_error:
            raise self.query_error
        rows = [
            SimpleNamespace(
                table_name=name,
                updated_at=None if millis is None else datetime.fromtimestamp(millis / 1000, tz=timezone.utc),
            )
            for name, millis in self.modified.items()
        ]
        return SimpleNamespace(result=lambda: rows)


class Inspector:
    def get_unique_constraints(self, table_name, schema_name):
        return []

    def get_foreign_keys(self, table_name, schema_name):
        return []

    def get_pk_constraint(self, table_name, schema_name):
        return {}

    def get_table_comment(self, table_name, schema_name):
        return {"text": None}


def build_source(modified, cataloged, changed=(), deleted=(), incremental=True, **pipeline):
    source = BigquerySource.__new__(BigquerySource)
    source.context = TopologyContextManager(source.topology)
    source.context.get_global().deleted_tables = [f"{SCHEMA_FQN}.{name}" for name in deleted]
    source.context.get().__dict__.update(
        database_service="demo_service", database="demo_project", database_schema="demo_dataset"
    )
    source.service_connection = BigQueryConnection(credentials={"gcpConfig": {}})
    source.source_config = DatabaseServiceMetadataPipeline(includeTags=False, **pipeline)
    source.status = Status()
    source.metadata = Catalog(cataloged)
    source.client = Warehouse(modified)
    source._inspector_map = {source.context.get_current_thread_id(): Inspector()}
    source._sharding_scopes = {}
    source._sharding_scope_lock = threading.Lock()
    source._table_obj_cache = LRUCache(10)
    source._dataset_obj_cache = LRUCache(10)
    source._ddl_local = threading.local()
    source.database_source_state = set()
    source.incremental = SimpleNamespace(enabled=incremental)
    source.incremental_table_processor = None
    if incremental:
        source.incremental_table_processor = BigQueryIncrementalTableProcessor(client=None)
        for name in changed:
            source.incremental_table_processor._changed_tables_map.update("demo_dataset", name, deleted=False)
        for name in deleted:
            source.incremental_table_processor._changed_tables_map.update("demo_dataset", name, deleted=True)
    return source


def run_dataset(source):
    """Walk the dataset's tables as a run does, returning the extracted names and the lifecycle by name."""
    results = list(source.process_nodes([source.topology.table]))
    assert [result.left for result in results if result.left] == []
    assert source.status.failures == []
    records = [result.right for result in results]
    life_cycles = [record for record in records if isinstance(record, OMetaLifeCycleData)]
    by_name = {record.entity_fqn.removeprefix(f"{SCHEMA_FQN}."): record.life_cycle for record in life_cycles}
    assert len(by_name) == len(life_cycles)
    return [record.name.root for record in records if isinstance(record, CreateTableRequest)], by_name


def test_data_only_change_refreshes_updated_without_extracting_the_table():
    source = build_source(
        modified={"orders": WRITTEN, "customers": WRITTEN, "countries": STORED},
        cataloged=[catalog_table("orders"), catalog_table("customers"), catalog_table("countries")],
        changed=["customers"],
    )

    extracted, life_cycles = run_dataset(source)

    assert extracted == ["customers"]
    assert set(source.client.extracted) == {"customers"}
    assert set(life_cycles) == {"customers", "orders"}
    orders = life_cycles["orders"]
    assert orders.updated.timestamp.root == WRITTEN
    assert orders.created.timestamp.root == CREATED
    assert orders.accessed.timestamp.root == ACCESSED
    assert orders.accessed.accessedByAProcess == "dashboard"


def test_last_modified_is_one_dataset_query_in_the_dataset_location():
    """`usageLocation` defaults to `us`, and a job routed there cannot see an EU dataset."""
    names = [f"table_{index}" for index in range(5)]
    source = build_source(modified=dict.fromkeys(names, WRITTEN), cataloged=[catalog_table(name) for name in names])

    _, life_cycles = run_dataset(source)

    assert set(life_cycles) == set(names)
    [(query, location)] = source.client.queries
    assert "`demo_project`.`demo_dataset`.__TABLES__" in query
    assert "region-" not in query
    assert location == "EU"


def test_only_tables_deleted_at_the_source_are_deleted():
    source = build_source(
        modified={"orders": WRITTEN, "countries": STORED},
        cataloged=[catalog_table("orders"), catalog_table("countries"), catalog_table("dropped")],
        deleted=["dropped"],
    )

    _, life_cycles = run_dataset(source)
    deletions = [result.right.entity.name.root for result in source.mark_tables_as_deleted()]

    assert set(life_cycles) == {"orders"}
    assert deletions == ["dropped"]


@pytest.mark.parametrize("stored", [WRITTEN, WRITTEN + 1])
def test_a_stored_time_that_is_not_older_is_not_sent(stored):
    source = build_source(modified={"orders": WRITTEN}, cataloged=[catalog_table("orders", updated=stored)])

    assert run_dataset(source) == ([], {})


def test_a_table_without_a_stored_life_cycle_gets_updated():
    table = catalog_table("orders")
    table.lifeCycle = None
    source = build_source(modified={"orders": WRITTEN}, cataloged=[table])

    _, life_cycles = run_dataset(source)

    assert life_cycles["orders"].updated.timestamp.root == WRITTEN


def test_a_table_the_source_reports_no_time_for_keeps_the_stored_one():
    source = build_source(modified={"orders": None}, cataloged=[catalog_table("orders")])

    assert run_dataset(source) == ([], {})


@pytest.mark.parametrize(
    "pipeline, refreshed",
    [
        ({}, {"orders", "tmp_orders", "orders_view"}),
        ({"tableFilterPattern": {"excludes": ["^tmp_.*"]}}, {"orders", "orders_view"}),
        (
            {"tableFilterPattern": {"includes": [r".*\.demo_dataset\.orders$"]}, "useFqnForFiltering": True},
            {"orders"},
        ),
        ({"includeViews": False}, {"orders", "tmp_orders"}),
        ({"includeTables": False}, {"orders_view"}),
    ],
)
def test_filters_are_respected(pipeline, refreshed):
    source = build_source(
        modified={"orders": WRITTEN, "tmp_orders": WRITTEN, "orders_view": WRITTEN, "not_cataloged": WRITTEN},
        cataloged=[
            catalog_table("orders"),
            catalog_table("tmp_orders"),
            catalog_table("orders_view", table_type=TableType.View),
        ],
        **pipeline,
    )

    _, life_cycles = run_dataset(source)

    assert set(life_cycles) == refreshed


def test_failed_source_lookup_keeps_the_stored_value_and_the_run():
    source = build_source(
        modified={"orders": WRITTEN, "customers": WRITTEN},
        cataloged=[catalog_table("orders"), catalog_table("customers")],
        changed=["customers"],
    )
    source.client.query_error = Forbidden("bigquery.tables.getData denied")

    extracted, life_cycles = run_dataset(source)

    assert extracted == ["customers"]
    assert set(life_cycles) == {"customers"}


def test_failed_catalog_lookup_keeps_the_stored_value_and_the_run():
    source = build_source(modified={"orders": WRITTEN}, cataloged=[catalog_table("orders")])
    source.metadata.life_cycle_error = ConnectionError("catalog unavailable")

    assert run_dataset(source) == ([], {})


@pytest.mark.parametrize("cloud_logging_failed", [False, True])
def test_full_extraction_reads_life_cycle_from_each_table_object_only(cloud_logging_failed):
    source = build_source(
        modified={"orders": WRITTEN, "countries": STORED},
        cataloged=[catalog_table("orders"), catalog_table("countries")],
        incremental=cloud_logging_failed,
    )
    if cloud_logging_failed:
        source.incremental_table_processor._query_failed = True

    extracted, life_cycles = run_dataset(source)

    assert extracted == ["orders", "countries"]
    assert {name: life_cycle.updated.timestamp.root for name, life_cycle in life_cycles.items()} == {
        "orders": WRITTEN,
        "countries": STORED,
    }
    assert source.client.queries == []


def test_a_dataset_leaving_shard_grouping_is_extracted_in_full_and_not_looked_up_again():
    """With grouping turned off, a cataloged shard family makes the run extract the whole dataset."""
    [shard] = inventory_families([SimpleNamespace(table_id="events_20260101", table_type="TABLE")]).values()
    family = catalog_table("events_yyyymmdd", table_type=TableType.Sharded)
    family.tableSharding = shard.descriptor("demo_project", "demo_dataset")
    source = build_source(
        modified={"orders": WRITTEN, "events_20260101": WRITTEN}, cataloged=[family, catalog_table("orders")]
    )

    extracted, life_cycles = run_dataset(source)

    assert extracted == ["orders", "events_20260101"]
    assert set(life_cycles) == {"orders", "events_20260101"}
    assert source.client.queries == []
